# Fortis AI service (Python)

Private Python intelligence code for Fortis. **Status: proposal on `feature/fortis-ai`, see [ADR 0003](../../docs/adr/0003-python-deterministic-analyzers.md) (pending team review).**


## What is here

| Path | Milestone | Purpose |
|---|---|---|
| `fortis_ai/schemas/money.py` | 1 | `BillingCycle` enum and validation for amounts (`Decimal`), currencies, and display rounding |
| `fortis_ai/analyzers/financial.py` | 1 | Financial Analyzer: `monthly_equivalent()` and `totals_by_currency()` |
| `fortis_ai/schemas/usage.py` | 2 | Usage inputs: `DailyUsageSummary`, `SourceCoverage`, `ObservationWindow`, `CoveragePolicy`, coverage states |
| `fortis_ai/analyzers/usage.py` | 2 | Usage Analyzer: `analyze_usage()` and its result types |
| `fortis_ai/schemas/monitoring.py` | 3 | Monitoring inputs: `SubscriptionSchedule`, `AlertPreferences`, `ReminderRecord`, states and date bases |
| `fortis_ai/analyzers/monitoring.py` | 3 | Monitoring Engine: `evaluate_monitoring()`, `dedup_key()` and their result types |
| `fortis_ai/schemas/orchestration.py` | 4 | Analysis request: `AnalysisRequest`, `PriceInput`, `UsageInput`, `MonitoringInput` |
| `fortis_ai/orchestration/analysis.py` | 4 | In-process analysis coordinator: `run_analysis()` and its result types |
| `fortis_ai/schemas/value.py` | 5 (draft) | Validated, immutable questionnaire, assessment request and evidence snapshot types |
| `fortis_ai/policies/value.py` | 5 (draft) | Pure `assess_value()` policy; returns a draft label, input provenance and reason codes |
| `tests/test_value.py` | 5 (draft) | Questionnaire validation, all four levels, coverage, missing data, boundaries and deterministic results |
| `fortis_ai/schemas/errors.py` | review | Structured, safe error details: `ErrorReason`, `RecordRef`, `MAX_RECORD_REFS` |
| `fortis_ai/schemas/time_zones.py` | review | Canonical IANA zone names from the pinned `tzdata` package |
| `fortis_ai/schemas/readonly.py` | review | `ReadOnlyDict`, the read-only mapping used inside frozen results |
| `tests/test_financial.py`, `tests/test_usage.py`, `tests/test_monitoring.py`, `tests/test_orchestration.py` | 1–4 | Unit tests (synthetic fixtures) |
| `fortis_ai/config.py` | agents | Settings from the environment / repository-root `.env` (Groq + Exa keys, model IDs) |
| `fortis_ai/llm/groq.py` | agents | One shared Groq client (OpenAI-compatible API, ADR 0004) |
| `fortis_ai/tools/web_search.py` | agents | Search provider switch (`SEARCH_PROVIDER`), Exa tools, shared prompt line (ADR 0005) |
| `fortis_ai/tools/searxng.py` | agents | Self-hosted SearXNG `web_search` tool (default provider; standard library only) |
| `fortis_ai/agents/research.py` | 7 (start) | Minimal Research Agent loop: Groq plans searches, SearXNG (or Exa) retrieves, answer cites URLs. No persistence or verification yet |
| `tests/test_agents_config.py`, `tests/test_research_agent.py`, `tests/test_searxng_search.py` | agents | Unit tests with fake Groq/Exa/SearXNG (no keys, no network) |
| `fortis_ai/policies/recommendation_rules.py` | 8 | Recommendation rules (no LLM): allowed actions per level, the facts the model sees, every validator ([ADR 0012](../../docs/adr/0012-recommendation-agent.md)) |
| `fortis_ai/agents/recommendation.py` | 8 | Recommendation Agent: one strict-JSON Groq call per user, per-item validation |
| `fortis_ai/api/recommendation_wire.py` | 8 | Contract of `POST /v1/recommendations/generate` |
| `tests/test_recommendation_rules.py`, `tests/test_recommendation_agent.py`, `tests/test_api_recommendation.py` | 8 | Rules, agent (fake Groq) and endpoint tests |
| `fortis_ai/agents/deadline.py` | chains | Time budget with checkpoints for one agent request; the price lookup uses it ([ADR 0014](../../docs/adr/0014-agent-chain-handoff-contracts.md)) |
| `tests/test_agent_call_budgets.py` | chains | Every agent: one Groq attempt, a timeout below the backend's read timeout; real SDK, mocked network |
| `tests/test_research_deadline.py` | chains | Lookup budget with a fake clock: capped Groq timeouts, refused steps, 503 code, configuration |
| `tests/test_price_check_contract.py` | chains | Reproduces the open Java/Python rounding gap in `price_check` (no rule changed) |
| `tests/test_contract_fixtures.py` | chains | Checks `docs/contracts/ai-api-v1` against the live routes; no personal data; error codes |

The analyzers are pure Python: their only runtime dependency is the pinned `tzdata` package (the IANA time-zone database, maintained by the CPython core team). The agent layer needs the optional `agents` extra (`openai`, `exa-py`). No FastAPI, monitoring collectors, or notification delivery yet.

## Milestone 5: questionnaire and draft value policy

`assess_value(ValueAssessmentRequest(...))` is an in-process, deterministic function. It consumes the existing Financial/Usage Analyzer outputs and explicit questionnaire answers. It does not call an LLM, read the clock, access PostgreSQL, or change subscriptions. It adds no dependency. Backend/private HTTP and mobile questionnaire integration belong to later integration work.

**Rubric status: draft for review, not approved for user-facing labels.** Results carry `policy_version = "value-v1-draft"`, `policy_status = "DRAFT"`, and a `POLICY_DRAFT` reason. The team must approve/version the rubric before labels are shown to users (ARCHITECTURE.md §9.4). These rules are conservative product-policy proposals, not learned classifications or calibrated probabilities.

`QuestionnaireResponse` matches the database vocabulary:

- `importance` and `satisfaction`: strict integers 1–5, or `None` for unanswered; booleans and numeric strings are rejected.
- `affordability`: `COMFORTABLE`, `MANAGEABLE`, `STRETCH`, `UNAFFORDABLE`.
- `replaceability`: `EASY`, `MODERATE`, `HARD`.
- Optional `purpose`: `PERSONAL`, `HOUSEHOLD`, `WORK`, `STUDY`, `OTHER`; optional notes up to 2,000 characters.
- Subscription ID, questionnaire version, and optional persisted response ID preserve provenance. The response must match the subscription being assessed.

Purpose is contextual and is retained in the evidence snapshot; it does not change the draft rules. Notes are not scored and are excluded from the response snapshot and object repr. They must not be logged or passed to a model by later integrations. All unanswered fields remain `None`.

| Draft result | Rule |
|---|---|
| `INSUFFICIENT_EVIDENCE` | No computed monthly cost, or any of importance/satisfaction/affordability/replaceability unanswered |
| `HIGH` | Importance ≥4, satisfaction ≥4, affordability comfortable/manageable |
| `LOW` | Importance ≤2, satisfaction ≤2, affordability stretch/unaffordable, easy replacement, **and** verified observed-zero usage under the full-window conditions below |
| `MODERATE` | Remaining cases with sufficient cost/questionnaire inputs, including weak declared value without adequate zero-usage evidence |

A zero qualifies only when the Usage Analyzer reports an exact zero with zero lower/upper bounds, an explicit coverage policy, `ADEQUATE_FOR_WINDOW`, 100% full-day coverage, observations in the window's timezone, and a window of at least 28 days. Every reported device relevant to the window must separately have adequate, full-day coverage in the window's timezone; a complete device cannot mask gaps on another. Devices revoked on/before the window start or first monitored after its end are historical context and do not invalidate current sources. An adequacy policy allowing 80% coverage does not make the remaining 20% known. Missing, partial, stale, revoked, short-window or timezone-mismatched observations on relevant sources cannot produce LOW. One observed second also blocks LOW. Observed zero on connected devices never overrides strong user-declared value, including shared/household use.

`evidence_quality = COMPLETE` means the cost and four required answers are available and that observed window meets those same coverage/window conditions. It never means every device or all personal usage was seen. Without those usage conditions, a HIGH/MODERATE result is `PARTIAL` and `provisional = True`. Missing required cost/answers returns `INSUFFICIENT`. `usage_missing` is true only when there are no observations; a partial zero is observed but remains inadequate evidence for LOW.

Results preserve the original decimal price/currency/cycle, questionnaire version/response ID/scored answers, usage analyzer and coverage-policy versions, window, service mapping, per-device qualification facts, coverage limitations and event references. Unknown totals stay `None`; different currencies are not combined, and absolute currency-dependent price thresholds are not invented. Usage `service_id` and subscription ID remain separate: callers must supply the canonical mapping explicitly. Spring Boot must authenticate, scope and authorize all input records; these Python checks do not establish ownership or consent. Typed usage outputs must come from the Usage Analyzer, not be fabricated from unvalidated client JSON.

Synthetic example, without usage:

```python
from fortis_ai.analyzers.financial import monthly_equivalent
from fortis_ai.policies.value import assess_value
from fortis_ai.schemas.value import QuestionnaireResponse, ValueAssessmentRequest

result = assess_value(ValueAssessmentRequest(
    subscription_id="synthetic-subscription",
    financial=monthly_equivalent("79.99", "MAD", "MONTHLY"),
    questionnaire=QuestionnaireResponse(
        subscription_id="synthetic-subscription", questionnaire_version="questionnaire-v1",
        importance=5, satisfaction=4, affordability="MANAGEABLE", replaceability="HARD",
    ),
))
assert result.level == "HIGH"
assert result.usage_missing and result.provisional
assert result.policy_status == "DRAFT"
```

Run `python -m pytest tests/test_value.py` from `ai/service`, or `python -m pytest` for the full service suite. The existing analyzer JSON boundary is still undecided; `Decimal`, `Fraction` and date fields need explicit wire encoding when private HTTP is implemented. Do not change the stored policy level through an LLM or turn LOW into automatic cancellation.

## Recommendation Agent (Milestone 8, ADR 0012)

Replaces the backend's fixed template sentences with personalized ones, without giving the model any authority.
**Python side built; the Spring Boot integration is not built yet**, so nothing calls it in the running app.

- **Endpoint:** `POST /v1/recommendations/generate`, service token required. Up to 20 subscriptions of one user
  in; per item `VALIDATED` (action + explanation) or `REJECTED` (reason codes) out. 503 `LLM_NOT_CONFIGURED` /
  `LLM_CALL_FAILED` / `LLM_INVALID_OUTPUT` when the model cannot answer. For every rejected item and every 503
  the backend stores its existing deterministic template.
- **Actions (V1):** `KEEP` / `REVIEW` only, from the policy level: `HIGH` → KEEP; `MODERATE` → KEEP or REVIEW;
  `LOW` → REVIEW; `INSUFFICIENT_EVIDENCE` → KEEP. The model never changes the level.
- **Limitation, `INSUFFICIENT_EVIDENCE` → KEEP:** kept for backend compatibility, but it means *"no change
  suggested yet"*, never *"keeping it is good"*. The explanation must say Fortis does not know enough yet, and
  endorsement wording is rejected. Do not count or show such a KEEP as a positive verdict (ADR 0012 §1).
- **What the model sees:** per item an opaque key (`s1`, …), merchant and plan (redacted, fenced), the billed price,
  the Financial Analyzer's monthly equivalent, the user's monthly total in that currency (only when the backend
  sends `includes_all_subscriptions: true` and every subscription could be counted, ADR 0014), the stored assessment, questionnaire scores, a renewal date (only
  `STATED_ON_EVIDENCE` / `USER_PROVIDED`, in the future, not during a trial), a verified price comparison and
  optional usage. **Never** user ids, subscription UUIDs, questionnaire response ids, notes, e-mails or receipts.
- **Validators** (`recommendation_rules.check`, full list in ADR 0012 §3): action in the allowed set; every
  amount, date and currency from the item's money/date facts (never from a merchant or plan name; no percentages,
  relative dates or currency symbols that are not the item's); usage frequency only with usage data and adequate
  coverage, and no "never uses" at all; official price only from the verified check, its own domain and its own
  direction; no tax/fee, cancellation (incl. auto-renew off, let it lapse), saving, refund, cheaper-plan,
  alternative, payment or "Fortis will…" language; no value label or endorsement beyond the policy's; no
  instruction text, ids, URLs, e-mails, markdown or non-English text; at most 400 characters. A name that itself
  carries a claim is checked like the rest of the text (the item then falls back to the template).
- **Model:** `GROQ_MODEL_RECOMMENDATION`, default `openai/gpt-oss-120b`; `temperature=0`; reasoning effort low;
  8,192 completion tokens (a cut-off answer is refused); one attempt, 25 s.
- **Tests** use a fake Groq client: no key, no network, no paid call.

## Agent chains: handoff contracts (ADR 0014)

No chain runs automatically yet, and there is no Python orchestrator. Spring Boot decides when an agent runs (ARCHITECTURE.md §3.6). This service guarantees the following for the planned chains:

- **Price lookup time budget:** `RESEARCH_LOOKUP_DEADLINE_SECONDS` (default 120 s, 10–140 s, below the backend's 150 s timeout).
- **VAT lookup time budget:** `RESEARCH_TAX_DEADLINE_SECONDS` (default 200 s, 10–230 s, below the backend's 240 s timeout). Longer, because it may read a tax code PDF (ADR 0017).
- **News lookup** (`POST /v1/research/news`, ADR 0018) uses the price lookup's budget. It reads no page: only search results, with their own titles and dates. Articles are context, never billing facts.
  - It is checked before each Groq call, search round and page fetch; the lookup then answers 503 `LOOKUP_DEADLINE_EXCEEDED`, and the backend retries.
  - Groq SDK retries are off for lookups. Exa requests time out after 10 s (`EXA_TIMEOUT_SECONDS`; exa-py's default is 600 s), like SearXNG and page fetches.
  - A step already running is not interrupted, and these timeouts apply per connect and per read, not per request. Time spent queued in the web server before the handler starts is not counted. So this is a budget, not a hard limit or an end-to-end deadline.
- **Call budgets (every agent endpoint):** one Groq attempt per request, SDK retries off, with a timeout at least 5 s below the backend's read timeout. The backend already retries (Discovery, Research) or falls back (chat, Recommendation). One exception: a chat step that hits Groq's per-minute limit (HTTP 429) waits for Groq's `retry-after` (at most 4 s) and tries once more; a longer wait or a second 429 returns `LLM_RATE_LIMITED` and the backend shows its fallback.

  | Endpoint | Groq timeout | Backend read timeout |
  |---|---|---|
  | Discovery | 25 s | 30 s (`fortis.ai.timeout`) |
  | Chat step | 15 s | 20 s (`fortis.chat.step-timeout`) |
  | Research lookup | at most 40 s per call, 120 s budget | 150 s |
  | Recommendation | 25 s | not built yet |

  These are limits per attempt, not end-to-end deadlines. The SDK's timeout applies to connecting and to each read, not to the whole request; DNS and time queued in the web server are not counted. Failures keep their codes (`LLM_CALL_FAILED`), and nothing else changes. `tests/test_agent_call_budgets.py` checks this against the backend's settings without changing them. See ADR 0014 §2.
- **Totals:** `includes_all_subscriptions` (default `false`) must be `true` before any monthly total reaches the model.
- **Contract fixtures:** `docs/contracts/ai-api-v1/`, synthetic, checked against the live routes.
- **Open decision:** the rounding rule for `price_check`. See ADR 0014 §6 and `tests/test_price_check_contract.py`.

## Offline evaluations (ADR 0015)

`python -m evals.offline` replays synthetic, hand-labelled cases through the real agent code with recorded model answers. It needs no key, no network and no cost. It reports guardrail metrics with their denominators and lists the known guardrail gaps. It measures the guardrails, not a real model's quality. See [`evals/README.md`](evals/README.md).

The live tier (`python -m evals.live.run`, [`evals/live/README.md`](evals/live/README.md)) does a dry run unless you pass `--execute` with `FORTIS_EVAL_LIVE=1` and `GROQ_API_KEY` in the environment. It is capped at 10 cases and 10 model calls and never runs in CI.

## Agents: setup and run

```bash
cd ai/service
python3 -m venv .venv && source .venv/bin/activate
pip install -e ".[test,agents,api]"   # what CI installs; without [api] the API and contract tests are skipped
python -m pytest -p no:cacheprovider  # all tests, as CI runs them: fakes only, no keys, no network
```

Put `GROQ_API_KEY` in the repository-root `.env` (git-ignored; see `.env.example`) and start the local SearXNG search (needs Docker; `SEARXNG_SECRET` must be set in `.env`):

```bash
pnpm infra:up          # from the repository root; SearXNG on http://localhost:8888
```

To use Exa instead, set `SEARCH_PROVIDER=exa` and `EXA_API_KEY`. Then:

```bash
python -m fortis_ai.agents.research "Official monthly price of Netflix Standard in Morocco"
```

The Research Agent's system prompt includes *"Call web_search before answering unless you're certain the answer can't have changed since your training cutoff."* and the §3.2 rules (memory is not evidence, cite URLs, say whether a source is official, never call a difference a tax without an official source). Results are not yet restricted to official domains: the allowlist is an open team decision (ARCHITECTURE.md §20).

## Financial Analyzer: rules the code enforces

- Money is `Decimal`. Floats, booleans, NaN/Infinity, exponents in strings, thousands separators, zero and negative amounts are rejected.
- **Input limits:** amounts from `0.0001` to `999,999,999,999.9999`, at most 4 decimal places (trailing zeros ignored), strings at most 32 characters. Out-of-range input raises `InvalidMoneyError` instead of being silently rounded.
- Supported cycles: `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, `UNKNOWN`. `UNKNOWN` means no equivalent is computed (`None`, never `0`).
- Intermediate values keep full precision (34 significant digits). Multiplications and sums are exact (any rounding raises). Only display values are rounded, `ROUND_HALF_UP` to 2 decimals.
- All arithmetic uses explicit `decimal` contexts, so results don't depend on the caller's `decimal.getcontext()`.
- Currencies are never converted or added together. Items with unknown amount or cycle are counted in `excluded_unknown`, not as zero.
- Monthly totals are computed as `sum(annual equivalents) / 12`, so a half-cent total such as 0.435 displays correctly as 0.44.
- Every result carries the `assumption` used and `analyzer_version`.

The reasoning for why 34 digits is enough under these limits is in the docstring of `fortis_ai/schemas/money.py`. Weekly uses 52 weeks per year: a temporary default listed in ADR 0003.

## Financial Analyzer: known limitations (by design for this milestone)

- **Currency codes are checked for format only** (three uppercase letters), not ISO 4217 membership: `ABC` and `XXX` pass. No dependency was added; an explicit allowlist in the shared contract is the proposed fix (ADR 0003, open question 4).
- **Zero prices are rejected.** Free plans, free trials and discounts need their own representation at the application layer (subscription state, a discount record with evidence), not a 0.00 price.
- **Display is always 2 decimals**, including for currencies with 0 (JPY) or 3 (KWD, TND) minor-unit digits.

## Usage Analyzer (Milestone 2)

Summarizes **observed** app usage per service from daily summaries sent by hypothetical, user-authorized monitoring sources (for example a future Android collector). No collector exists yet; `UsageSource.TEST_FIXTURE` is for tests and demos.

### Inputs

- `DailyUsageSummary`: `event_id`, `source`, `device_id`, `service_id`, `day` (local date), `time_zone`, `observed_seconds` (int, 0–86,400), `day_coverage` (`FULL_DAY` / `PARTIAL_DAY`).
- `SourceCoverage`: for each (source, device), the device's time zone, the monitored service IDs, `monitoring_started_on`, `synced_through` and `revoked_on`. **This is metadata about what a source reports it monitored. It does not prove consent or device ownership; the backend checks authentication, ownership and consent.**
- `ObservationWindow(start, end, time_zone)`: inclusive, 1–366 days.
- `CoveragePolicy(policy_version, min_full_day_ratio)`: optional, explicit and versioned. There is no default threshold.

### Rules

- **Missing is not zero.** A day with no row is *missing* (unknown). A verified zero needs an explicit `0`-second `FULL_DAY` row. A `0` on a `PARTIAL_DAY` is not a verified zero. With no observations at all, totals and active-day counts are `None`.
- **Every window day falls in exactly one class** per device: active, verified zero, partial zero, missing (during monitoring but no row), or not monitored (before monitoring started, after the sync point, or on or after revocation).
- **No activity is accepted before `monitoring_started_on`, on or after `revoked_on`, or after `synced_through`.** Such rows are rejected, as are rows from unknown devices, rows for services the device doesn't monitor, and rows whose time zone differs from the device's.
- **Duplicates:** identical retries are counted once (`duplicates_ignored`). The same event ID with different content, or two event IDs for the same source, device, service and day, raises `ConflictingEventError`.
- **Cross-device totals:** `exact_seconds` is set only when exactness is established, meaning no day has activity on two devices and every device reports in the window's time zone. Otherwise only `lower_bound_seconds` and `upper_bound_seconds` are given, and `CROSS_DEVICE_TOTAL_UNCERTAIN` is set. All of these figures describe the **included observations**: rows whose device-local date falls in the window. They are never the user's real total. `observation_scope` says how those rows were selected:
  - `WINDOW_TIME_ZONE`: the rows are the activity inside the window.
  - `DEVICE_LOCAL_DATES` (status `TIME_ZONES_DIFFER`): some rows were selected by another zone's dates, so they may include activity just outside the window and miss activity just inside it, as seen in the window's zone.

  The definition and the assumptions are in the `analyzers/usage.py` docstring.
- **Identifiers (assumptions the backend must guarantee):**
  - `service_id` means the same service on every device and source. Rows are grouped by exact, case-sensitive string; package names and aliases aren't mapped.
  - Event IDs are unique across devices and sources.
  - A device is identified by its source and device ID together.
- **Time zones:** dates are local to each device's declared IANA zone name. A name must be well-formed **and** an exact name in the pinned `tzdata` package (see [Time zones](#time-zones)). `Foo/Bar` and `AFRICA/CASABLANCA` are rejected, and so are abbreviations and offsets (`GMT`, `CET`, `+01:00`). Zones are compared by exact, case-sensitive name and never converted. A device in another zone gets per-device results with `TIME_ZONE_MISMATCH`, can't make coverage adequate, and makes cross-device figures bounds only.
- **Coverage:**
  - Each device's own state is preserved.
  - The service state is not the worst device state: a device revoked in the past doesn't invalidate a current, fresh device.
  - Days with no full-day evidence from any device in the window's zone are listed in `coverage_gaps`.
  - `ADEQUATE_FOR_WINDOW` requires an explicit `CoveragePolicy`; without one, the best state is `PARTIAL`.
- **No claims about payment or non-use.** No result field refers to payment, subscription state or non-use. Every service result carries `COVERAGE_LIMITED_TO_CONNECTED_DEVICES`.
- Results are frozen, hashable, versioned (`usage-v1`, plus the policy version), and don't depend on input order.

```python
from datetime import date
from fractions import Fraction
from fortis_ai.analyzers.usage import analyze_usage
from fortis_ai.schemas.usage import (
    CoveragePolicy, DailyUsageSummary, ObservationWindow, SourceCoverage, UsageSource,
)

tz = "Africa/Casablanca"
window = ObservationWindow(date(2026, 11, 1), date(2026, 11, 30), tz)
phone = SourceCoverage(UsageSource.TEST_FIXTURE, "phone-1", tz, {"canva"},
                       monitoring_started_on=date(2026, 10, 1), synced_through=date(2026, 11, 30))
rows = [DailyUsageSummary("e1", UsageSource.TEST_FIXTURE, "phone-1", "canva",
                          "2026-11-08", tz, 840, "FULL_DAY")]

report = analyze_usage(rows, [phone], window)
canva = report.service("canva")
canva.devices[0].active_days         # 1
canva.devices[0].missing_days        # 29: unknown, not zero
canva.coverage_state                 # CoverageState.PARTIAL (no policy given)
canva.cross_device.exact_seconds     # 840 (single device)
```

## Monitoring Engine (Milestone 3)

A pure planner that decides which **renewal** and **trial-end** reminders are due on a given date. It doesn't send, schedule, persist or deliver anything, and it never reads the clock. Price-change detection, stale-connection warnings and quiet hours are not part of it.

### Inputs

- `SubscriptionSchedule`: backend-validated facts for one subscription.
  - `state`: one of the 10 states in §6.
  - `next_renewal_on` and `trial_ends_on`, each with a `DateBasis`: `STATED_ON_EVIDENCE`, `USER_PROVIDED`, `ESTIMATED` or `UNKNOWN`.
  - `billing_date_time_zone` and `evidence_refs`.
  - A date must be `None` exactly when its basis is `UNKNOWN`. `STATED_ON_EVIDENCE` requires at least one evidence reference.
- `AlertPreferences`: `preference_version`, `time_zone`, `renewal_lead_days`, `trial_lead_days` (each 0–60 days, no duplicates, no built-in defaults), and `allow_estimated_dates`, which is **off by default**.
- `ReminderRecord`: a reminder the backend already handled, given as structured fields (subscription, kind, target date, lead days) with status `QUEUED` or `DELIVERED`. Deduplication-key strings are never parsed.
- `evaluate_monitoring(schedules, preferences, as_of, user_ref, history)`:
  - `as_of` is the user's local date in `preferences.time_zone`, worked out by the caller.
  - `user_ref` is an opaque internal ID that scopes deduplication keys. It must not be an email address or other personal data.

### Rules

- **No claims about outcomes.** A reminder says a renewal is *expected* or a trial *ends* on a date, together with that date's basis. No charge, renewal, cancellation or trial conversion is inferred.
- **States:**
  - `CONFIRMED_BILLING` and `LIKELY` get renewal reminders, if their date basis allows it.
  - `CANCELLATION_REQUESTED` gets renewal reminders flagged `CANCELLATION_UNCONFIRMED`.
  - `TRIAL` gets trial-end reminders only, flagged `TRIAL_CONVERSION_UNKNOWN`.
  - `CANCELLED_CONFIRMED`, `EXPIRED`, `PAUSED`, `PAYMENT_FAILED`, `POSSIBLE` and `UNKNOWN` get none.
- **Dates:**
  - Unknown dates never produce reminders.
  - Estimated dates produce reminders only with `allow_estimated_dates=True`, and stay labelled `ESTIMATED`. Otherwise the status is `ESTIMATED_DATE_SUPPRESSED`.
  - A target date in the past gives `TARGET_DATE_PASSED`, not "renewed".
- **Due reminders:**
  - A reminder fires on the target date minus its lead days, and is due once that date has arrived and the target hasn't passed.
  - Each subscription gets **at most one** candidate per run: the most recent due lead, marked as a catch-up if it's late. Older due leads are skipped.
  - Later leads are kept: `next_check_on` gives the next fire date.
- **Deduplication:**
  - A reminder's identity is user + subscription + kind + target date + lead days.
  - `dedup_key()` turns that into an opaque, deterministic string.
  - History matching uses the structured fields. Passing earlier reminders back as history gives no repeats.
- **Changed dates.** V1 assumes one relevant upcoming occurrence per subscription and kind. With no occurrence IDs, another target date in history is classified by where it falls:
  - **After `as_of`:** a date correction. It's flagged `TARGET_DATE_CHANGED`, queued reminders for it are superseded, and delivered ones are listed in `delivered_for_previous_targets`.
  - **On `as_of`:** ambiguous. It may be a billing cycle that rolled today or a correction, so it's *not* reported as a correction. A queued reminder for it is withdrawn with reason `OCCURRENCE_NO_LONGER_CURRENT`.
  - **Before `as_of`:** a past occurrence, such as a previous billing cycle. A stale queued reminder for it is superseded with reason `TARGET_DATE_PASSED`.

  The new date gets its own reminders. **Delivered reminders are never superseded on any path, because they can't be recalled.**
- **User scoping and concurrency:** the backend must pass only the authenticated user's history, together with that user's `user_ref`. `ReminderRecord` has no user field, so **Python can't verify who owns a history record**: another user's records would be treated as this user's. Deduplication keys make reruns idempotent but **don't guarantee exactly-once delivery**. See [Backend responsibilities](#backend-responsibilities-not-implemented-here) for what the backend must do.
- **Time zones:**
  - All arithmetic is on local calendar dates; nothing is converted.
  - A missing billing-date zone is flagged `BILLING_DATE_ZONE_UNKNOWN`; one that differs from the user's is flagged `BILLING_DATE_ZONE_DIFFERS`.
  - Zone names are validated against the pinned `tzdata` package, as in the Usage Analyzer.
- **Output:** frozen, hashable, versioned (`monitoring-v1`, plus the preference version), carries evidence references, and doesn't depend on input order. Candidates contain no user-facing text; the app localizes it.

```python
from datetime import date
from fortis_ai.analyzers.monitoring import evaluate_monitoring
from fortis_ai.schemas.monitoring import AlertPreferences, SubscriptionSchedule

prefs = AlertPreferences("prefs-v1", "Africa/Casablanca", renewal_lead_days=(7, 3, 1), trial_lead_days=(3, 1))
canva = SubscriptionSchedule("canva", "CONFIRMED_BILLING", "2026-12-21", "STATED_ON_EVIDENCE",
                             billing_date_time_zone="Africa/Casablanca", evidence_refs=["ev-001"])

report = evaluate_monitoring([canva], prefs, as_of=date(2026, 12, 19), user_ref="user-001")
c = report.candidates[0]
c.lead_days, c.is_catch_up          # (3, True): one catch-up, the 7-day lead is skipped
report.status("canva").next_check_on  # date(2026, 12, 20): the 1-day lead is kept
```

## Analysis coordinator — "Orchestrator V1" (Milestone 4)

**This is not the system orchestrator.** The Spring Boot backend remains the authoritative orchestrator (ARCHITECTURE.md §3.3, §5). It owns events, persistence, authentication, consent, ownership checks, retries, the outbox and notification delivery. `run_analysis()` is an **in-process analysis coordinator**: one synchronous call for one user that runs the three deterministic components and combines their results. It does not persist, send, schedule or deliver anything, reads no clock, and calls no LLM or network service.

### Request (`fortis_ai/schemas/orchestration.py`)

`AnalysisRequest(request_id, user_ref, as_of, time_zone, prices=None, usage=None, monitoring=None)`. A component set to `None` is not requested.

- `prices`: one `PriceInput(subscription_id, amount, currency, billing_cycle)` per subscription. The price fields are passed to the Financial Analyzer unchanged; it remains their only validator.
- `usage`: `UsageInput(summaries, coverage, window, policy=None, service_ids=())`.
- `monitoring`: `MonitoringInput(schedules, preferences, history=())`. `history` must already be scoped to the authenticated user by the backend.

**Security boundary:** the coordinator performs **no authentication, authorization, consent or ownership checks**, and doesn't claim to. `user_ref` is an opaque value trusted as given, not a verified identity. The backend must authenticate the caller and scope every input to that user before calling `run_analysis()`. That includes every `ReminderRecord` in the Monitoring history, because the records carry no user field. `user_ref` and `history` are passed to the Monitoring Engine unchanged.

The request envelope is validated **before any component runs** (`InvalidAnalysisRequestError`):

- IDs, a strict `as_of` date, and a `time_zone` that is an exact name in the pinned `tzdata` package.
- At least one component requested, element types, and unique price `subscription_id`s (checked in linear time).
- **Request-size limits** (`REQUEST_LIMITS_VERSION = "request-limits-v1"`). Each collection is measured before it is fully read: `len()` when available, otherwise at most limit + 1 items. The error names the collection and the limit, never its contents.

  | Collection | Limit |
  |---|---|
  | `prices` | 1,000 |
  | Monitoring `schedules` | 1,000 |
  | Monitoring `history` | 10,000 |
  | Usage `summaries` | 100,000 |
  | Usage `coverage` | 50 |
  | Usage `service_ids` | 500 |
  | `monitored_service_ids` per coverage record | 500 |
  | `evidence_refs` per schedule | 50 |
  | Reminder lead days per kind | 10 |

  These limits are a second line of defense. The backend must enforce them first, and the future FastAPI layer must also cap the request body size.
- **V1 cross-component policy:**
  - the Usage window's zone and the Monitoring preference zone must equal the request's `time_zone`;
  - the Usage window must end on or before `as_of`.

  Usage and Monitoring do **not** need to share a date window.

All collections are frozen into tuples. `subscription_id` (Financial, Monitoring) and `service_id` (Usage) are kept **independent**: no mapping between them is assumed or invented.

### Execution and results

- Requested components run in a fixed order (Financial, Usage, Monitoring), each through its existing public function. They are independent: a known domain error in one never stops the others.
- **Financial** runs per price:
  - invalid prices become per-item errors;
  - totals cover only the computed items;
  - currencies stay separate.

  Every supplied price is counted exactly once: `computed_items + unknown_items + failed_items == len(items)`. Consumers use these **structured fields**, never a note:

  | Input | Component status | Counted in | In totals |
  |---|---|---|---|
  | `prices=None` | `NOT_REQUESTED` | — | — |
  | `prices=()` | `SUCCEEDED` | nothing | nothing; `totals_complete=False`, note `FINANCIAL_NO_PRICES_SUPPLIED` |
  | Valid known price | `SUCCEEDED` | `computed_items` | yes |
  | Unknown amount or cycle | `SUCCEEDED` (not an error) | `unknown_items` | **no, never as zero**; note `FINANCIAL_TOTALS_EXCLUDE_UNKNOWN_PRICES` |
  | Invalid price (zero, negative, malformed) | `PARTIAL` or `FAILED` | `failed_items` | no; note `FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS` |

  `totals_complete` is `True` only when at least one price was supplied and every one was computed. Only then are the totals confirmed totals of the supplied prices. Empty totals never mean the user spends nothing. Zero prices stay rejected in V1.
- **Cross-check notes** come from each item's outcome (`FinancialItemResult.price_state`: `COMPUTED` or `UNUSABLE_PRICE`), not just from which IDs were supplied:
  - `SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE`: scheduled, with no `PriceInput` at all (`NO_PRICE_INPUT`);
  - `SUBSCRIPTION_SCHEDULED_WITH_UNUSABLE_PRICE`: scheduled, with a `PriceInput` that is invalid or unknown;
  - `SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE`: a `PriceInput` (of any state) with no schedule.

  `AnalysisResult.note_details` lists the affected subscription IDs per note, sorted, in the same order as `notes`.
- **Usage** and **Monitoring** are all-or-nothing, as designed. One invalid record fails that component; no record is ever dropped to make the rest succeed.
- **Monitoring** receives `user_ref`, `as_of` and `history` exactly as given. Its candidates and superseded reminders are returned as data only.
- **Errors:**
  - Known domain errors become a `ComponentError` with a stable `code` and a fixed, safe `description`. The raw exception message, which can contain input values, is never returned.
  - The codes are `INVALID_PRICE_INPUT`, `INVALID_USAGE_INPUT`, `CONFLICTING_USAGE_EVENTS` and `INVALID_MONITORING_INPUT`.
  - Usage and Monitoring errors also carry a structured `reason` (`ErrorReason`), `record_refs` and `refs_truncated`, set at the original raise site **only when the culprit is known**:
    - event IDs, for conflicting events, duplicate observations and rows inconsistent with coverage;
    - a device (source plus pseudonymous device ID), for conflicting coverage;
    - subscription IDs, for conflicting schedules, history about unknown subscriptions, and conflicting history (never its dates or lead days).

    References are deduplicated, sorted, and capped at 20, with `refs_truncated=True` when there were more. Request-wide errors (for example `AS_OF_OUT_OF_RANGE`) and errors raised while building an input object have no references; none are ever invented. Financial item errors keep `item_id`.
  - **Unexpected exceptions (bugs) propagate** and are never turned into results.
- **No retries:** every component is deterministic, so a retry would return the same result.
- **Overall status:**
  - `COMPLETED`: every requested component succeeded;
  - `PARTIAL`: some requested work succeeded and some failed, including a partially successful Financial analysis;
  - `FAILED`: nothing requested succeeded.

  Components that weren't requested don't affect it. A run with **no** requested component can't report `COMPLETED`: `AnalysisRequest` rejects it, and `run_analysis()` raises `InvalidAnalysisRequestError` even if a request bypassed that check. `COMPLETED` means no requested component reported an error; it doesn't mean the totals are complete (see `totals_complete`).
- **Output:** frozen, versioned (`orchestrator-v1`, plus each component's version), echoes `request_id`, and doesn't depend on input order. `CurrencyTotals.by_currency`, `ERROR_DESCRIPTIONS` and `REQUEST_LIMITS` are read-only dicts (`ReadOnlyDict`). Results are **comparable but not guaranteed hashable**. `dataclasses.asdict`, `copy.deepcopy` and `pickle` work. For JSON, `Decimal` and `date` values need explicit encoding (e.g. `json.dumps(dataclasses.asdict(result), default=str)`); the shared Java–Python wire format is still to be defined.

```python
from datetime import date
from fortis_ai.orchestration.analysis import run_analysis
from fortis_ai.schemas.orchestration import AnalysisRequest, PriceInput

result = run_analysis(AnalysisRequest(
    request_id="req-001", user_ref="user-001", as_of=date(2026, 12, 14), time_zone="Africa/Casablanca",
    prices=(PriceInput("canva", "110.00", "MAD", "MONTHLY"), PriceInput("broken", "-5", "MAD", "MONTHLY")),
))
result.status                                  # RunStatus.PARTIAL
result.financial.output.failed_items           # 1 (excluded from totals)
result.financial.errors[0].code                # ErrorCode.INVALID_PRICE_INPUT
result.financial.output.totals_complete        # False: the totals leave out "broken"
result.note_details[0].subscription_ids        # ('broken',)
```

## Time zones

- Every zone name in every input is checked against the zone list of the **pinned `tzdata` package** (`tzdata==2026.6`, see `pyproject.toml`), never against the host's `/usr/share/zoneinfo`. The same names are accepted on macOS, Linux and in slim containers.
- `zoneinfo.ZoneInfo(name)` is deliberately not used for validation: on a case-insensitive filesystem (default macOS) it resolves `AFRICA/CASABLANCA`, which Linux rejects.
- A name must also be well-formed (`UTC` or `Area/Location[/Sub]`), so database entries such as `EST`, `GMT`, `CET` and `Factory` stay rejected. Links such as `US/Pacific` and `Etc/GMT+1` (which means UTC−1) are accepted as written. Different names are never treated as equivalent.
- Validation only. No `ZoneInfo` object is created and no date is ever converted: all dates stay local calendar dates.
- If `tzdata` is missing or its zone list is empty, validation raises `TimeZoneDatabaseUnavailableError` (a `RuntimeError`): the deployment is broken, not the input.
- **Contract change (review corrections):** names that were well-formed but not in the database (`Foo/Bar`) used to be accepted and are now rejected. Bumping the `tzdata` pin can add or remove names. The backend's Java time-zone database must stay compatible, and the backend should validate with `ZoneId` too.

## Financial Analyzer usage

```python
from fortis_ai.analyzers.financial import monthly_equivalent, totals_by_currency

canva = monthly_equivalent("110.00", "MAD", "MONTHLY")
canva.monthly_equivalent_display   # Decimal('110.00')
canva.annual_equivalent_display    # Decimal('1320.00')

adobe = monthly_equivalent("260.00", "MAD", "UNKNOWN")
adobe.monthly_equivalent           # None — cycle unknown, nothing guessed

totals = totals_by_currency([canva, adobe])
totals.by_currency["MAD"].monthly_total_display  # Decimal('110.00')
totals.excluded_unknown                           # 1
```

## Running the tests

Requires Python 3.11+. From `ai/service/`:

```bash
python3 -m venv .venv
.venv/bin/pip install -e '.[test,agents,api]'   # pytest, the pinned tzdata, the agent SDKs and FastAPI
.venv/bin/python -m pytest -p no:cacheprovider
```

CI runs these commands on Ubuntu for Python 3.11 and 3.14 (the `python` job in `.github/workflows/ci.yml`). With only `.[test]`, the analyzer tests run but the agent, API and contract tests are skipped.

The repository `.gitignore` ignores the virtual environment and Python caches (`.venv/`, `__pycache__/`, `.pytest_cache/`, `*.egg-info/`).

## Backend responsibilities (not implemented here)

This Python package can't enforce any of the following. They belong to the Spring Boot backend (ARCHITECTURE.md §3.3, §5), and none of them is implemented yet.

- **Identity and access:** authenticate the caller, check consent, and load only that user's data. Every input passed to `run_analysis()`, including each `ReminderRecord`, must already be scoped to the authenticated user. Python can't verify ownership of the history it receives.
- **Stable user identifiers:** `user_ref` must be a stable, pseudonymous ID. Deduplication keys embed it, so changing it would make already-delivered reminders look new.
- **Reminder uniqueness:** persist each reminder with a **database unique constraint on its structured identity**: user, subscription, alert kind, target date and lead days. Don't rely only on the `dedup_key` string, which also embeds the engine version (`monitoring-v1|…`); a version bump would otherwise let a delivered reminder be sent again.
- **Transactional outbox:** write the notification row and its outbox event in the **same database transaction**, then deliver from the outbox with a worker.
- **No exactly-once claim:** the two mechanisms do different jobs:
  - *Duplicate prevention* (unique constraint plus transactional outbox): at most one notification row per reminder identity, however many workers or reruns.
  - *External delivery*: providers retry at least once. A crash between the provider accepting a message and the row being marked sent can produce a second delivery. Use a provider idempotency key only where the provider documents one.

  End-to-end exactly-once delivery is not guaranteed, and must not be claimed.
- **Safe public errors:** exception messages (`InvalidAnalysisRequestError`, `InvalidUsageError`, `InvalidMonitoringError`, `InvalidMoneyError`) are developer messages and can contain input values. The backend and the future FastAPI boundary must map them to stable public error codes, never forward them, and keep them out of user-visible logs. A `ComponentError` inside a result is already safe.
- **Request limits:** enforce `request-limits-v1` and a body-size cap before calling the analyzers.
- **Still pending:** the shared Java–Python contract (field names, decimal and date encoding, error codes) and real end-to-end integration tests. Nothing here is integrated with a backend yet.

## Integration (planned, not implemented)

Stage 2 of ADR 0003: expose the analyzers through private FastAPI endpoints that only the backend calls. The backend stays responsible for authentication, device ownership and consent before any usage row reaches the analyzer. For monitoring, the backend also stores reminder history and deduplication keys per user, runs the engine on `next_check_on`, converts `notify_on` to an exact time, applies quiet hours, and delivers notifications. The current backend is the TypeScript/Fastify API in `backend/api`. JSON amounts will be decimal strings; `shared/contracts` still uses integer minor units, so the boundary needs a conversion until the contracts are reconciled.
