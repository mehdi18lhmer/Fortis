# ADR 0003 — Implement the deterministic analyzers in Python (proposal)

**Status:** **PROPOSED — requires team review.** Not accepted. Until it is accepted, `ARCHITECTURE.md` remains the source of truth and has deliberately not been changed. Scope of the experiment: the `feature/fortis-ai` branch.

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
| Time zones | Days are local to the device's declared IANA zone (on both the summary and `SourceCoverage`; they must match). The window declares its own zone. Zones are compared by exact name, never converted; aliases count as different. **Validation is format-only**: names are not verified against the IANA database (no host time-zone database needed), so well-formed nonexistent names such as `Foo/Bar` pass. Device zone changes are not supported |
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
