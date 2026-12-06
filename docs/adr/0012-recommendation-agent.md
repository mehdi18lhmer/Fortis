# ADR 0012 — Recommendation Agent: personalized KEEP / REVIEW suggestions with per-item template fallback

**Status:** Proposed (Python side built on 2026-12-06; Spring Boot integration built on 2026-12-06 behind `fortis.recommendation.agent.enabled`, off by default; awaiting the project owner's review and one supervised live Groq call).

**Date:** 2026-12-06

## Context

- Ticket: "AI-generated suggestions; current recommendations use templates."
- Today `RecommendationTemplates.draft()` (Spring Boot) turns each value assessment into a fixed English sentence: `HIGH`/`INSUFFICIENT_EVIDENCE` → `KEEP`, `MODERATE`/`LOW` → `REVIEW`. It is correct and safe, but impersonal: it never mentions the renewal date, the user's own answers or a verified official price.
- ARCHITECTURE.md §3.4 and §10 already plan a Recommendation Agent (Groq `openai/gpt-oss-120b`) whose proposals are checked by deterministic validators, with templates when the LLM is unavailable. §11.2 lists `POST /v1/recommendations/generate`; it did not exist.
- Constraints that do not change:
  - The value level comes only from the versioned Value Assessment Policy; no LLM may change it (§19.9).
  - No cancellation, payment or alternative claim without evidence; model memory is never evidence (§19.10, §19.11).
  - Missing usage is unknown, never zero (§19.6). Usage data is not wired yet (the usage branch is unmerged).
  - The draft-policy gate stays: a recommendation is `PRESENTED` only for an approved policy version (`PolicyApprovals`). Today every recommendation is `DRAFT` and the app shows none.
  - The Python service has no database access and never sees a user id (§19.3).

## Decision

### 1. Scope of V1

- Actions: **`KEEP` and `REVIEW` only**, restricted by the policy level exactly as the template does today:

  | Policy level | Allowed actions |
  |---|---|
  | `HIGH` | `KEEP` |
  | `MODERATE` | `KEEP`, `REVIEW` |
  | `LOW` | `REVIEW` |
  | `INSUFFICIENT_EVIDENCE` | `KEEP` |

  `DOWNGRADE`, `COMPARE_ALTERNATIVE` and `CONSIDER_CANCELLATION` are never offered in V1. The allowed set is computed in Python (`policies/recommendation_rules.py`), never by the model, and sent to the model per item.
- **Known limitation: `INSUFFICIENT_EVIDENCE` → `KEEP`.** The mapping is kept for backend compatibility (it matches `RecommendationTemplates` and the stored action enum), but here `KEEP` only means *"no change suggested yet"*, not *"keeping it is good"*. Lack of evidence is never presented as proof of value: for this level the explanation must say plainly that Fortis does not know enough yet (`UNCERTAINTY_NOT_STATED` otherwise), and endorsement or "nothing needs to change" wording is rejected (`KEEP_PRESENTED_AS_BENEFICIAL`). A stored `KEEP` for this level must not be counted or shown as a positive verdict anywhere (mobile, Fori, reports). A separate action such as `NO_SUGGESTION_YET` would be clearer, but it needs a backend enum and a schema change, so it is a team decision for later.
- Language: **English only** (as the templates).
- The model writes the explanation and chooses within the allowed set. It is personalized from facts Fortis already holds and validated.

### 2. The private endpoint `POST /v1/recommendations/generate`

- Spring Boot sends, for up to 20 subscriptions of one user: merchant, plan, state, the raw price (same shape as `/v1/value/assess`), the stored value assessment, the questionnaire answers (enums and 1–5 scores; **never notes**), the renewal date with its basis, a verified official price comparison (only `SAME` / `YOU_PAY_MORE` / `YOU_PAY_LESS`), and optional usage.
- Python reuses its deterministic components to build the facts the model sees:
  - **Financial Analyzer**: `monthly_equivalent()` recomputes each monthly cost (a computed cost is never taken from JSON, like `/v1/value/assess`); `totals_by_currency()` gives the user's monthly total per currency, only when every subscription could be counted.
  - **Monitoring rules**: an `ESTIMATED` date, a date in the past, or a renewal date during a trial is not used (same rules as the Monitoring Engine).
  - **Usage**: optional; `UNKNOWN`, `NONE_CONNECTED`, `REVOKED` coverage or no active-day count means the usage fact is `null`.
- **What reaches Groq:** per item an opaque key (`s1`, `s2`, …) and the facts above. **Never** a user id, a subscription UUID, a questionnaire response id, notes, emails, receipt text or evidence ids. Merchant and plan names pass the Discovery Agent's `redact()` (e-mail, phone, card-like numbers) and are fenced as untrusted data.
- One Groq call per request, strict JSON schema, `temperature=0`, `reasoning_effort="low"`, `max_completion_tokens=8192`, one attempt (no SDK retry: the backend falls back instead), 25 s timeout. An answer cut off at the token limit (`finish_reason="length"`) is never used.
- **Price comparison consistency (422 otherwise):** `price_check` requires the user's price; same currency and billing cycle (`ANNUAL` = `YEARLY`); `result` and `difference` must equal what the prices give (rounded to 0.01); `checked_on` not after `as_of`.

### 3. Deterministic validation, per item

Each proposal is checked on its own (`recommendation_rules.check`). A failed item is returned as `REJECTED` with its reason codes; the others stay `VALIDATED`. Rejected when:

- the action is not in the item's allowed set (`ACTION_NOT_ALLOWED`); the item is missing, duplicated or malformed (`NOT_RETURNED`, `DUPLICATE_ITEM`, `MALFORMED_ITEM`); unknown keys are dropped; a validator crash rejects that item only (`VALIDATION_ERROR`);
- **amounts** (`UNGROUNDED_AMOUNT`, `UNGROUNDED_CURRENCY`, `COMPUTED_FIGURE`): a number next to a currency must be a money fact (billed, monthly, total, official, difference); any other number must be a fact (days, counts, scores, years of known dates); a currency code, symbol or word (`$`, `dollars`, `DH`…) must be the item's; no percentages, "twice"/"half", or spelled-out amounts. Digits glued to a code (`MAD999`) count;
- **dates** (`UNGROUNDED_DATE`): ISO, numeric (either day/month order), written or month-only dates must match a fact; relative dates ("next week", "in two weeks") are refused; "renews soon" without a renewal date is refused;
- **usage**: frequency words without usage (`USAGE_CLAIM_WITHOUT_DATA`) or unless coverage is `ADEQUATE_FOR_WINDOW` (`USAGE_CLAIM_BEYOND_COVERAGE`); absolute claims ("never use", "haven't used", "inactive") always (`ABSOLUTE_USAGE_CLAIM`);
- **research prices**: official / standard / list / advertised price, "on their website" or a "more/less than" comparison without a verified check (`OFFICIAL_PRICE_WITHOUT_CHECK`); a domain other than `source_domain` (`UNGROUNDED_SOURCE`); a direction against the check's result (`CONTRADICTS_PRICE_CHECK`);
- **claims**: cancellation incl. "turn off auto-renewal", "let it lapse", "end your subscription" (narrow disclaimers such as "Nothing is cancelled automatically" are allowed); saving, discount, refund, free plan; downgrade, alternatives, "replace" / "instead" (quoting the user's own "easy to replace" answer is allowed when answers exist); tax, fees, surcharges; payment claims ("you were charged", "your card"; "paid plan" is allowed); Fortis acting ("Fortis paused it", "we will switch");
- **judgments**: a value label different from the policy level; loaded words ("waste", "overpriced", "not worth"); endorsement ("worth keeping") unless the level is `HIGH`; for `INSUFFICIENT_EVIDENCE`, `KEEP_PRESENTED_AS_BENEFICIAL` / `UNCERTAINTY_NOT_STATED` (§1);
- "you told us …" without questionnaire answers; a `facts_used` entry whose fact is `null`;
- **injection and identity**: instruction-like text ("ignore previous instructions", "system prompt", fences) (`INSTRUCTION_TEXT`); an id, item key, e-mail or URL; markdown; empty or over 400 characters (refused before any other check); not English (Arabic or other non-ASCII letters outside names, or French/Spanish function words) (`NOT_ENGLISH`).

**Merchant and plan names** are evidence of nothing: numbers, dates and currencies inside a name never ground a claim. A clean name ("Microsoft 365", "Disney+", "شاهد") is removed on word boundaries before the claim checks, so it causes no false positive and cannot splice words together. A name that carries a claim, an amount, a domain (e.g. `example.com`) or an instruction is **not** removed, so the item falls back to the template. UUIDs inside names are redacted before the model sees them.

Whole-call failures (provider error, invalid JSON, missing key) return 503 with a stable code, like the other agents.

### 4. Fallback stays in Spring Boot

- `REJECTED` items, a 503, a timeout or the feature flag off → the backend stores **today's template** for that item. The analysis never fails or retries because of the LLM.
- No new job and no workflow change: the backend calls the endpoint inside the existing `ANALYSIS` step, after `/v1/value/assess` and **before** its transaction (ADR 0008 forbids automatic job chaining in `workflows-v1`; this is one step, not a chain).
- Validated items are stored with `model_version`, `prompt_version` and `agent_run_id` (columns exist since V4/V8; `agent_runs` already allows role `RECOMMENDATION`). **No migration.**
- The `DRAFT` / `PRESENTED` gate is unchanged.

## Consequences

- Suggestions can say *why* in the user's terms ("renews on 2026-12-21", "you rated it 2 of 5", "you pay 11.00 MAD more than the official price on canva.com") while every number and date is traceable to stored facts.
- Users still see nothing until the team approves a value-policy version; tests and `agent_runs` show the behaviour meanwhile.
- The validators are conservative, pattern-based English checks: some good sentences will be rejected (for example "whether it is good value" for a non-`HIGH` item, or any sentence with a name such as "Save|Co"). The template then applies, which is the safe direction. Patterns cannot prove the absence of every unsafe paraphrase; the strict schema, the prompt and the per-item template fallback are the other layers.
- Groq strict mode: its documentation confirms `strict: true`, required fields and `additionalProperties: false` for `openai/gpt-oss-120b`; it does not explicitly confirm `enum` inside nested array items. The Python validators re-check every field, so a schema Groq would not enforce still cannot pass an invalid item. Groq also recommends putting instructions in the user message for reasoning models; V1 keeps a system prompt, as the Discovery Agent does. Both are to be confirmed with one supervised live call before rollout.
- Groq receives merchant and plan names and the user's questionnaire scores for each analyzed subscription. This is within §13 (minimum needed) but must be covered by the CNDP / cross-border review before real users (§20).
- Cost: one call per analysis run per user (daily only for users with an upcoming renewal). Skipping unchanged inputs is a later optimization.
- `DOWNGRADE` with a verified cheaper official plan, other languages and usage facts are later steps; each needs its own validator change.

## Tests

- `ai/service/tests/test_recommendation_rules.py`: allowed actions per level; fact building (cost, totals, renewal rules, trial, usage unknown ≠ zero, redaction); every rejection rule; accepted personalized sentences.
- `ai/service/tests/test_recommendation_agent.py` (fake Groq, no network): request shape and strict schema; no UUID, response id or user data in the model request; prompt injection through a merchant name is held back; unknown, duplicated and missing items; invalid output and provider errors.
- `ai/service/tests/test_api_recommendation.py`: service token, versioned contract, 422 without echoing input, 503 codes.
- `ai/service/tests/test_recommendation_review.py`: regressions from the pre-commit review — every former bypass (names, glued amounts, symbols, relative dates, coverage, sources, directions, lapse/refund/fee wording, French, injection text), the `INSUFFICIENT_EVIDENCE` rules, former false positives, contract invariants (each item once and in order; empty, duplicated, junk and oversized answers; cut-off answers; validator crash per item) and price-comparison consistency.
- Backend: `RecommendationAgentTest` (the request equals `docs/contracts/ai-api-v1/recommendations-generate/request-analysis-v1.json`; the fixture answer; flag off; more than 20; items Python would refuse left out; every per-item check; failure and timeout never throw), `HttpRecommendationAgentClientTest` (real HTTP with the response fixture, wrong request id, blank model, 503, timeout), `RecommendationAgentIntegrationTest` on PostgreSQL (model text with `model_version`, `prompt_version` and `agent_run_id`; `agent_runs` rows linked to the subscription, analysis run and assessment; rejected and failed calls keep templates; the analysis still completes; DRAFT gate unchanged; a repeated run asks once), and `AnalysisServiceIntegrationTest` (flag off: no call, no row).
