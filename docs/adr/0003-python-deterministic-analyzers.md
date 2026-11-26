# ADR 0003 — Implement the deterministic analyzers in Python (proposal)

**Status:** **Accepted** on 2026-11-26 through [ADR 0004](0004-four-agents-groq-value-policy.md): the analyzers stay in Python and `ARCHITECTURE.md` now says so. (Originally proposed on `feature/fortis-ai`; the interim TypeScript backend mentioned below has since been deleted.)

**Date:** 2026-11-20

## Context

- `ARCHITECTURE.md` (edition 2026-11-14) places the three deterministic analyzers — Financial Analyzer, Usage Analyzer, Monitoring Engine — inside the **Spring Boot** modular monolith (§2 diagram "Rules" box, §3 table, §5 packages `finance/`, `usage/`, `monitoring/`). The private Python FastAPI service holds only the two LLM agents and the MLP (§3, §11.2).
- Spring Boot does **not exist** in the repository yet. The only running backend is the legacy TypeScript/Fastify API in `backend/api` (see [ADR 0002](0002-subscription-intelligence-pivot.md)).
- The MLP's seven semantic features (§9.2) are largely analyzer outputs: `monthly_equivalent_price` (Financial), `monthly_usage_hours` / `weekly_usage` / `usage_frequency` (Usage), `price_change_indicator` (Financial), `subscription_duration`. §15 already places `app/ml/features.py` in the Python service. Computing features in one language and analyzer results in another risks two diverging definitions of the same number.
- The ML/AI workstream needs working, tested analyzers now to build feature snapshots and a rules baseline (§9.4), without waiting for the Java backend.

## Proposed decision

1. **Analyzers are pure Python functions** in `ai/service/fortis_ai/analyzers/` — deterministic, no I/O, no database, no network, no LLM. Same input → same output. Each result carries the assumption used so it can be explained and audited.
2. **The analyzers are not a system of record.** They compute; they never persist, never decide subscription state, never send notifications. Persistence, ownership checks, consent and user identity stay in the backend (§19 rules 3–4).
3. **Interim backend:** on this branch the existing TypeScript/Fastify backend is treated as the current system of record. This does not replace the Spring Boot target in `ARCHITECTURE.md`; it only avoids blocking on it. Nothing in `backend/` is modified by this ADR.
4. **Integration path (staged):**
   - **Stage 1 (this milestone):** importable library + unit tests only. No HTTP, no FastAPI.
   - **Stage 2:** expose the analyzers through the private FastAPI service as internal endpoints (proposed name: `POST /internal/analyze/financial`; this endpoint is **not** in §11.2 and would need to be added). The backend calls it service-to-service, validates the response, and stores it with the analyzer version. The mobile app never calls Python directly (§2 trust boundary).
   - **Stage 3:** when Spring Boot exists, the team chooses between keeping the Python endpoint or porting the functions to Java with the Python tests as the reference fixtures.
5. **Money contract at the boundary:** JSON amounts are **decimal strings** (§11.3), parsed to Python `Decimal`. `shared/contracts` currently uses integer minor units (`Money.amount: number`); conversion happens at the backend boundary until the contracts are reconciled into one versioned schema (§21 rule 5).

## Temporary defaults used by Milestone 1 (replaceable, per §20)

| Topic | Default |
|---|---|
| Billing cycles | `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, `UNKNOWN` |
| Weekly → annual | × 52 weeks (not 52.18); monthly = annual ÷ 12 |
| Quarterly | monthly = amount ÷ 3; annual = amount × 4 |
| Yearly | monthly = amount ÷ 12 |
| Unknown cycle or amount | No equivalent computed (`None`), never `0` |
| Precision | Explicit 34-digit `Decimal` contexts (never the caller's thread context). Multiplications and sums are exact (an `Inexact` trap raises otherwise); only divisions by 3 or 12 round, at 34 digits. No rounding before display |
| Display rounding | `ROUND_HALF_UP` to 2 decimal places, display only, in an explicit display context |
| Totals | Monthly total = sum of exact annual equivalents ÷ 12 (one division), so half-cent totals aren't displayed one cent low |
| Currency | **Format only**: 3 uppercase letters. Not checked against the ISO 4217 list (`ABC`, `XXX` pass); no dependency added. Never converted, never summed across currencies |
| Amount input | `Decimal`, `int`, or plain decimal string (`"110.00"`); floats, booleans, NaN/Infinity, exponents in strings, thousands separators, zero and negative amounts are rejected |
| Amount limits | `0.0001` ≤ amount ≤ `999,999,999,999.9999`; at most 4 decimal places (the largest ISO 4217 minor unit; trailing zeros ignored); strings at most 32 characters. These bounds are what make 34 digits provably enough for exact display rounding (reasoning in `fortis_ai/schemas/money.py`) |
| Zero / free / discount | Zero prices are rejected. Free plans, trials and discounts need a separate application-layer representation (subscription state, discount record with evidence) |
| Display decimals | Always 2, even for currencies with 0 or 3 minor-unit digits |

## Temporary defaults used by Milestone 2 — Usage Analyzer (replaceable, per §20)

Approved for implementation on `feature/fortis-ai`; still part of this **proposed** ADR.

| Topic | Default |
|---|---|
| Input unit | One `DailyUsageSummary` per source + device + service + local day; integer seconds, 0–86,400 (24 h cap, so 25-hour DST days aren't fully representable) |
| Missing vs zero | No row = missing (unknown). Verified zero = explicit 0-second `FULL_DAY` row. A 0 on a `PARTIAL_DAY` isn't a verified zero. No implicit zeros from missing rows. With no observations, totals and active days are `None` |
| Day classes | Each device-day in the window is exactly one of: active, verified zero, partial zero, missing (monitored, no row), not monitored (before start, after `synced_through`, on or after `revoked_on`) |
| Monitoring period | Rows before `monitoring_started_on`, on or after `revoked_on`, or after `synced_through` are rejected |
| Duplicates | Identical retries counted once. Same event ID with different content, or two event IDs for one source/device/service/day, raise `ConflictingEventError` (no revisions in `usage-v1`) |
| Time zones | Days are local to the device's declared IANA zone (on both the summary and `SourceCoverage`; they must match). The window declares its own zone. Zones are compared by exact name, never converted; aliases count as different. A name must be well-formed **and** an exact name in the pinned `tzdata` package (changed by the review corrections, below; formerly format-only, so `Foo/Bar` passed). Device zone changes are not supported |
| Cross-device total | Defined as wall-clock seconds during which at least one monitored device had the service active, over the **included observations** only (rows whose device-local date is in the window); never the user's real total. Exact only if no day has activity on 2+ devices and all contributing devices use the window's zone. Otherwise bounds: per-day max (lower) and per-day sum capped at 86,400 s (upper); across zones, largest device total and sum of totals. `observation_scope` = `WINDOW_TIME_ZONE` or `DEVICE_LOCAL_DATES`; with the latter, bounds refer to the included rows, not necessarily to activity inside the window in the window's zone |
| Identifiers | `service_id` must mean the same service on every device and source (exact, case-sensitive match; canonicalizing package names and aliases is the backend's job). Event IDs must be unique across devices and sources. A device is (source, device_id) |
| Device coverage state | `REVOKED` (revoked by window end) → `NONE_CONNECTED` (started after window) → `UNKNOWN` (no sync point) → `STALE` (synced before window end) → `ADEQUATE_FOR_WINDOW` (explicit policy met, same zone) → `PARTIAL` |
| Service coverage state | **Not the worst device state.** From devices in the window's zone: none listed → `NONE_CONNECTED`; none in zone → `UNKNOWN`; no current device → `REVOKED`/`NONE_CONNECTED`; no current device synced through window end → `UNKNOWN`/`STALE`; else `ADEQUATE_FOR_WINDOW` if an explicit policy is met by full-day evidence from all in-zone devices (past ones included), otherwise `PARTIAL`. Past revocations are reported as `HISTORICAL_SOURCE_REVOKED` and gaps as `coverage_gaps` |
| Adequacy | No universal threshold and no default policy. `CoveragePolicy(policy_version, min_full_day_ratio: Fraction)` must be passed explicitly; without it, the best state is `PARTIAL` (`NO_ADEQUACY_POLICY`) |
| Authorization | `SourceCoverage` is observational metadata, not proof of consent or ownership. Authentication, device ownership and consent are enforced by the backend; the analyzer only checks consistency |
| Claims | No payment, subscription-state or non-use claims. Every service carries `COVERAGE_LIMITED_TO_CONNECTED_DEVICES` |
| Window | Inclusive local dates, 1–366 days. Rows outside it are validated and deduplicated, then ignored and counted |
| Ratios | Exact `Fraction`s; conversion to floats is left to the feature pipeline |
| Sources | `ANDROID_USAGE_STATS`, `DESKTOP_COMPANION`, `TEST_FIXTURE`: hypothetical labels; no collector is implemented |

## Temporary defaults used by Milestone 3 — Monitoring Engine (replaceable, per §20)

Approved for implementation on `feature/fortis-ai`; still part of this **proposed** ADR.

| Topic | Default |
|---|---|
| Scope | Pure planner of reminder candidates due on `as_of`, for **upcoming renewals** and **trial ends** only. No sending, scheduling, persistence, delivery or clock reads. Price-change detection, stale-connection warnings and quiet hours are out of scope |
| Inputs | `SubscriptionSchedule` (state, dates with a `DateBasis`, billing-date zone, evidence refs), `AlertPreferences` (zone, lead days, `allow_estimated_dates`), structured `ReminderRecord` history (`QUEUED` / `DELIVERED`), explicit `as_of`, opaque `user_ref` |
| Trust | Schedules must be backend-validated. Dates are claims, never proof of a charge, renewal, cancellation or trial conversion. A date is `None` exactly when its basis is `UNKNOWN`; `STATED_ON_EVIDENCE` needs evidence refs |
| States | Renewal reminders: `CONFIRMED_BILLING`, `LIKELY`, `CANCELLATION_REQUESTED` (flagged `CANCELLATION_UNCONFIRMED`). Trial reminders: `TRIAL` (flagged `TRIAL_CONVERSION_UNKNOWN`; a renewal date is not used). None: `CANCELLED_CONFIRMED`, `EXPIRED`, `PAUSED`, `PAYMENT_FAILED`, `POSSIBLE`, `UNKNOWN` |
| Estimated dates | `allow_estimated_dates` defaults to **False**: status `ESTIMATED_DATE_SUPPRESSED`, no candidate. When True, candidates keep basis `ESTIMATED` and flag `ESTIMATED_DATE`; never described as stated or confirmed. Dates are never derived from billing cycles in this milestone |
| Lead days | Explicit per kind; 0–60 days, no duplicates, no built-in defaults (the mobile app's 3 and 7 days are not assumed). Lead 0 = on the target date |
| Due rule | Fire date = target − lead. On `as_of ≤ target`, at most **one** candidate per subscription: the most recent due lead; `is_catch_up` when its fire date is before `as_of`. Older due leads are skipped (`OLDER_LEADS_SKIPPED`); later leads are kept via `next_check_on` |
| Past and unknown | Target before `as_of`: `TARGET_DATE_PASSED`, no candidate, never "renewed". Unknown date: `NO_DATE`, no candidate |
| Deduplication | Identity = (user_ref, subscription, kind, target date, lead days). `dedup_key` is a deterministic, opaque string from those fields; history is matched on structured fields, never by parsing keys |
| History and changes | Only `QUEUED` reminders can be superseded (target changed or passed, date unknown, estimated suppressed, state ineligible, lead removed, replaced by a more recent lead, kind no longer applicable). `DELIVERED` reminders are never superseded on any path (cannot be recalled) and are reported in `delivered_for_previous_targets`. **V1 assumes one relevant upcoming occurrence** per subscription and kind. A different target in history counts as a **correction** only if it is **after** `as_of`. On `as_of` it is ambiguous (cycle rolled today, or a correction): not reported as a correction, and a queued reminder for it is withdrawn with reason `OCCURRENCE_NO_LONGER_CURRENT`. Before `as_of` it is a past occurrence (stale queued reminders: `TARGET_DATE_PASSED`). A changed date gets its own reminders. Reminders for two future occurrences at once are unsupported |
| User scope and delivery | History must be scoped to the authenticated user by the backend (`ReminderRecord` has no user field, so Python can't verify ownership). Deduplication keys make reruns idempotent but do **not** guarantee exactly-once delivery. The backend must enforce a **unique constraint on the structured identity** (user, subscription, alert kind, target date, lead days), not only on the `dedup_key` string, which embeds the engine version; write the notification row and its outbox event in one transaction; keep `user_ref` stable; and expect at-least-once delivery from providers (refined by the review corrections, below) |
| Time zones | `as_of` and reminder dates are local dates in the preference zone. Billing-date zone missing → `BILLING_DATE_ZONE_UNKNOWN`; different → `BILLING_DATE_ZONE_DIFFERS`. No conversion, no shifting. Names are validated against the pinned `tzdata` package (review corrections). `notify_on` → instant and quiet hours are the backend's job |
| Validation | IDs, dates (strict `YYYY-MM-DD`, no datetimes), states, bases, lead days and booleans are validated. Identical duplicate schedules and history records are tolerated; conflicting ones are rejected with an order-independent error. History for a subscription not in the input is rejected. `as_of` ≥ `date.min` + 60 days |
| Output | Frozen, hashable, versioned `monitoring-v1` with `preference_version` and evidence refs; sorted by subscription; independent of input order; no user-facing text |

## Temporary defaults used by Milestone 4 — analysis coordinator, "Orchestrator V1" (replaceable, per §20)

Approved for implementation on `feature/fortis-ai`; still part of this **proposed** ADR.

| Topic | Default |
|---|---|
| Role | **The Spring Boot backend remains the authoritative system orchestrator** (ARCHITECTURE.md §3.3, §5): events, persistence, authorization, consent, retries, outbox, notification delivery. The Python `run_analysis()` is an **in-process analysis coordinator** for one user and one synchronous call, not a competing orchestrator |
| Interface | `run_analysis(request: AnalysisRequest) -> AnalysisResult`. Request: `request_id`, `user_ref`, `as_of`, `time_zone`, optional `prices` / `usage` / `monitoring` inputs (`None` = not requested) |
| Envelope validation | Before any component runs: IDs, strict `as_of`, time-zone validation (against `tzdata` since the review corrections), at least one component, element types, unique price subscription IDs, and the `request-limits-v1` size limits. V1 policy: Usage window zone and Monitoring preference zone must equal the request zone; the Usage window must end on or before `as_of`. Usage and Monitoring need not share a window |
| Components | Called only through their public functions (no duplicated business logic), in a fixed order, independently: a known domain error in one never stops the others |
| Identifiers | `subscription_id` (Financial, Monitoring) and `service_id` (Usage) stay independent; no mapping is invented until a canonical one is approved. A mismatch between priced and scheduled subscriptions is reported as a note, not an error |
| Financial | Per price item. Invalid items are reported individually; totals cover successful items only, flagged (`totals_exclude_failed_items`, `FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS`); currencies stay separate |
| Usage, Monitoring | All-or-nothing as designed; records are never dropped to make the rest succeed. Monitoring gets `user_ref`, `as_of` and `history` exactly as given; its output is data only (no persistence, sending or scheduling) |
| Security boundary | The coordinator performs **no authentication, authorization, consent or ownership checks** and does not claim to. `user_ref` is trusted as given, not a verified identity. The backend must authenticate the caller and scope every input to that user first, including every `ReminderRecord` (records carry no user field) |
| Incomplete totals | Identified by structured fields, never only by a note: `totals_exclude_failed_items` (True exactly when `failed_items > 0`), component status `PARTIAL`, and per-item `error`. Distinct from `totals.excluded_unknown` (valid prices with unknown amount or cycle) |
| Errors | Known domain errors → stable `ErrorCode` + fixed safe description; raw exception messages are not returned. Unexpected exceptions (bugs) propagate |
| Retries | None: all components are pure and deterministic |
| Status | `COMPLETED` (all requested succeeded), `PARTIAL` (some requested work succeeded and some failed, incl. partial Financial), `FAILED` (no requested work succeeded); `NOT_REQUESTED` never lowers it |
| Determinism | No clock, randomness, generated IDs, filesystem, network or logging; inputs frozen into tuples; results equal across reruns and input orderings; versioned `orchestrator-v1` plus component versions |
| Later stages | Feature snapshots and the MLP can become dependent stages (skipped when an upstream stage fails); Discovery stays upstream (its output must be validated and persisted by the backend first); Recommendation explanations and the chatbot remain separate backend calls. No plugin registry until there are dependent stages |

## Review corrections (2026-11-23, before merge)

Applied after the code review of PR #398 and approved for implementation on `feature/fortis-ai`; still part of this **proposed** ADR. Nothing had been released or persisted, so the component versions (`financial-v1`, `usage-v1`, `monitoring-v1`, `orchestrator-v1`) were **not** bumped. Any later change to these contracts after results are persisted must bump them.

| Topic | Decision |
|---|---|
| Nothing requested | `run_analysis()` raises `InvalidAnalysisRequestError` when no component is requested, even if the request bypassed its own validation; it never reports `COMPLETED` for a run that did nothing |
| Empty and unknown prices | `prices=None` → `NOT_REQUESTED`. `prices=()` → `SUCCEEDED`, `totals_complete=False`, note `FINANCIAL_NO_PRICES_SUPPLIED` (empty totals never mean zero spending). Unknown amount or cycle → `SUCCEEDED`, counted in `unknown_items`, left out of totals (never zero), note `FINANCIAL_TOTALS_EXCLUDE_UNKNOWN_PRICES`. Zero and negative prices stay rejected |
| Financial output | `FinancialOutput` gains `computed_items`, `unknown_items` and `totals_complete` (`True` only when at least one price was supplied and all were computed). `computed + unknown + failed == len(items)` |
| Cross-check notes | Based on item outcomes (`PriceState`: `NO_PRICE_INPUT`, `UNUSABLE_PRICE`, `COMPUTED`). New note `SUBSCRIPTION_SCHEDULED_WITH_UNUSABLE_PRICE`; `SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE` keeps its meaning (no `PriceInput`). `AnalysisResult.note_details` gives sorted subscription IDs per note |
| Error details | `InvalidUsageError`, `ConflictingEventError` and `InvalidMonitoringError` gain optional `reason` (`ErrorReason`), `record_refs` (`RecordRef`: event, pseudonymous device or subscription ID) and `refs_truncated`, set at the raise site only when attribution is reliable; sorted, deduplicated, capped at 20. `ComponentError` carries the same fields. Messages are unchanged and never public. Request-wide errors and errors raised while building inputs have no references |
| Immutability | `CurrencyTotals.by_currency`, `ERROR_DESCRIPTIONS` and `REQUEST_LIMITS` are `ReadOnlyDict` (a `dict` subclass that rejects every ordinary write). `MappingProxyType` was rejected because it breaks `copy.deepcopy` and `dataclasses.asdict`, which FastAPI's encoder uses. Results are comparable but not guaranteed hashable |
| Request limits | `request-limits-v1`: prices 1,000; schedules 1,000; history 10,000; usage summaries 100,000; coverage 50; `service_ids` 500; `monitored_service_ids` 500 per coverage record; `evidence_refs` 50 per schedule; lead days 10 per kind. Measured before full reading; safe messages naming the collection only. Duplicate price IDs are found in linear time. The backend enforces them first |
| Time zones | Exact membership in the zone list of the pinned PyPI `tzdata` package (`tzdata==2026.6`), plus the existing format rule. Not `ZoneInfo(name)` (case-insensitive on macOS) and not the host database. Missing database → `TimeZoneDatabaseUnavailableError`. Validation only; no date is converted. **Contract change:** `Foo/Bar` and `AFRICA/CASABLANCA` are now rejected. This is the package's first runtime dependency |
| Backend duties | Documented in `ai/service/README.md` ("Backend responsibilities"): authentication, consent, user-scoped data, structured unique constraint, transactional outbox, no exactly-once claim, stable `user_ref`, mapping raw exception messages to public codes, request limits. Not implemented in this pass |
| CI | A `python` job in `.github/workflows/ci.yml` runs the four suites on Ubuntu for Python 3.11 and 3.14 |

## Consequences

- **Positive:** one definition of each feature/analyzer number shared by the rules baseline and the MLP pipeline; fast unit testing; no dependency on the unbuilt Java backend.
- **Negative:** contradicts §3/§5 of `ARCHITECTURE.md` until accepted; adds a service-to-service hop for numbers the backend could compute itself; risk of duplicated logic if Java later re-implements it (mitigated by sharing test fixtures).
- **If accepted**, `ARCHITECTURE.md` must be updated in: §2 (move "Rules" into the Python subgraph or mark as callable), §3 (component location), §5 (`finance/`, `usage/`, `monitoring/` become callers/persisters), §11.2 (new internal endpoint), §15 (`ai/service/`, `ai/training/` paths instead of `services/ai/`, `ml/`).
- **If rejected**, the Python code remains useful as the ML feature pipeline and as reference fixtures for the Java port.

## Alternatives considered

- **Java-first (as written in `ARCHITECTURE.md`):** blocked until Spring Boot is scaffolded.
- **Python as reference only, Java owns production (Option B):** same logic in two languages from day one.
- **TypeScript in `backend/`:** `backend/` is legacy relative to the target, and the ML pipeline is Python.

## Open questions for review

1. Who owns the analyzer contract (backend or ML team)?
2. Is `× 52` acceptable for weekly plans, or should it be `365.25 / 7`?
3. How are free plans, trials and discounts represented at the application layer (zero prices are rejected by the analyzer)?
4. Should the currency be restricted to an explicit, versioned allowlist (today `shared/contracts` has `MAD`, `EUR`, `USD`), or validated against the full ISO 4217 list (which needs a data source or dependency)?
5. Should display use each currency's ISO minor-unit digits instead of always 2?
6. Are the amount limits (≤ 999,999,999,999.9999, ≤ 4 decimal places) acceptable for all target markets?
7. Usage: how should corrected daily summaries be sent (revision number, or replace-by-key), now that a second event for the same day is rejected?
8. Usage: how should devices that change time zone (travel) be handled?
9. Usage: who defines and versions the `CoveragePolicy` used for `ADEQUATE_FOR_WINDOW`, and on what evidence?
10. Usage: should data from a revoked source still be analyzed, or must it be excluded or deleted under the retention policy (§13)? The analyzer currently uses whatever the backend passes in.
11. Usage: who maps app package names and aliases to a canonical `service_id` (e.g. one service with different Android and desktop identifiers), and where is that mapping versioned?
12. Usage: who issues event IDs, and how are they namespaced so they're unique across devices and sources?
13. Usage: should the window carry a real time-zone conversion (requires a time-zone database such as `tzdata`, a new dependency on some platforms) so other-zone devices can be aligned, instead of being reported only as `DEVICE_LOCAL_DATES` bounds?
14. Monitoring: default lead days for new users. The mobile app currently uses 3 (`reminderDays`) and 7 (`isRenewingSoon`); the architecture example is 7.
15. Monitoring: may estimated dates ever produce reminders (`allow_estimated_dates`), and with what wording? Who may enable it?
16. Monitoring: should next dates be derived from the billing cycle, and with which month-end rule (e.g. Jan 31 + 1 month)?
17. Monitoring: confirm the state rules, especially reminders for `CANCELLATION_REQUESTED` and none for `PAYMENT_FAILED` and `POSSIBLE`.
18. Monitoring: on a date change, should users get a "date changed" notice, and should small shifts re-alert at all?
19. Monitoring: is one catch-up reminder for late runs right, or should overdue reminders be skipped?
20. Monitoring: which time zone are stated billing dates in (merchant's or user's), and who records it?
21. Monitoring: who converts `notify_on` to an instant, applies quiet hours, and owns the `tzdata` question for delivery?
22. Monitoring: what is `user_ref` (an internal ID, never personal data), and does the backend store `dedup_key` or the structured identity as its unique constraint?
23. Monitoring: a subscription still in `TRIAL` after its trial end gets `TARGET_DATE_PASSED` and no renewal reminder until the backend updates its state. Is that acceptable?
24. Monitoring: should history carry occurrence IDs, so that a cycle rolling on the renewal day can be told apart from a correction away from today? V1 treats that case as ambiguous and only withdraws the queued same-day reminder.
25. Monitoring: which concurrency control will the backend use (unique constraint, outbox, locking) so that one reminder is delivered at most once per user and key?
26. Contracts: `shared/contracts` needs an optional next-renewal date, a date basis, a trial-end date and a trial-ending alert kind; `BillingCycle` should match the Python one.
27. Coordinator: should the Python coordinator exist long-term, or should the backend call each component directly? It is justified mainly by future dependent stages (feature snapshots, MLP) and a single internal endpoint.
28. Coordinator: a future `/internal/analyze` endpoint is not in ARCHITECTURE.md §11.2. Should it be added, and with what input size limits (rows, subscriptions, history records)?
29. Coordinator: is a partially successful Financial analysis (totals over valid items, clearly flagged) acceptable, or must Financial be all-or-nothing?
30. Coordinator: who owns the canonical `subscription_id` ↔ `service_id` mapping needed for a per-subscription view and ML feature snapshots?
31. Coordinator: who generates `request_id`, and is it only for tracing or also an idempotency key at the transport layer?
32. Coordinator: should the V1 cross-component policy (same zone everywhere; usage window ending by `as_of`) stay strict, or become warnings?

Partly answered by the review corrections: 22 (unique constraint on the structured identity), 25 (unique constraint plus transactional outbox; no exactly-once claim) and 28 (input size limits, `request-limits-v1`). Question 13 remains open: `tzdata` now validates names, but no date is converted.

33. Time zones: who owns bumping the `tzdata` pin, and how is it kept compatible with the Java time-zone database used by Spring Boot?
34. Time zones: should links (`US/Pacific`) and `Etc/GMT±N` names (whose sign is inverted) be accepted, or only canonical zone names?
35. Errors: is returning pseudonymous device IDs in `record_refs` acceptable under the privacy review, and who guarantees that device IDs are never hardware identifiers?
36. Limits: are the `request-limits-v1` numbers right for real users, and should the public API document them?
