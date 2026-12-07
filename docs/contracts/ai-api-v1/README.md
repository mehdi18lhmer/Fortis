# Contract fixtures: `ai-api-v1` (Spring Boot ↔ Python AI service)

One versioned source for the JSON that crosses the private boundary (ARCHITECTURE.md §11.2, §21.5). The Python service's tests check every file here (`ai/service/tests/test_contract_fixtures.py`). The backend's integration tests can load the same files, so both sides test against one example of each message.

**All data here is SYNTHETIC.** There are no real users and no real offers. For example, "80 MAD" for Netflix Standard is **not** a real price. Every id is `00000000-0000-4000-8000-…`. There are no e-mail addresses, tokens or keys; a test enforces this.

| File | Endpoint | What it shows |
|---|---|---|
| `research-lookup/request.json` → `response-completed.json` | `POST /v1/research/lookup` | One verified official price; one model claim dropped because its quote was not in the search results |
| `research-lookup/request-unsupported-provider.json` → `response-provider-not-supported.json` | same | A provider with no official domain: no search, `agent: null` |
| `recommendations-generate/request-whole-set.json` → `response-whole-set.json` | `POST /v1/recommendations/generate` | All the user's subscriptions (`includes_all_subscriptions: true`), with a verified `price_check`; one item `VALIDATED`, one `REJECTED` (the backend stores its template for it) |
| `recommendations-generate/request-analysis-v1.json` → `response-analysis-v1.json` | same | **What the backend sends in V1** (see below): the whole set (`includes_all_subscriptions: true`), `price_check: null` and `usage: null` on every item, a yearly price. HIGH and LOW are `VALIDATED`; the INSUFFICIENT_EVIDENCE item is `REJECTED`, so the backend stores its template |
| `recommendations-generate/request-follow-up-batch.json` | same | A batch or follow-up (`includes_all_subscriptions: false`): no monthly total reaches the model; unknown usage stays `null` |
| `errors.json` | both | Every status and `detail` code, and what the backend should do with it |
| `manifest.json` | — | Index of the files above (endpoint, request or response, expected status) |

## Rules for the backend

- Send exactly the request shapes. Requests refuse unknown fields (`extra = forbid`) and answer 422 without echoing the input.
- Response fixtures are what the real route returns. Only `agent.latency_ms` varies (set to `0` here).
- Money is a decimal string (`"110.0000"`, `"11"`), never a float. `null` is not `0`.
- `price_check.difference` is the absolute difference rounded to 2 decimals, as `PriceComparison.plain` writes it. **Open decision:** for a non-zero difference below 0.005 the two sides disagree. See [ADR 0014](../../adr/0014-agent-chain-handoff-contracts.md) and `ai/service/tests/test_price_check_contract.py`.
- `includes_all_subscriptions`: send `true` only when `items` are all of this user's subscriptions in this analysis run (at most 20). Otherwise leave it out or send `false`.

## Backend V1 integration of `/v1/recommendations/generate` (built in Spring Boot)

The Python side is built ([ADR 0012](../../adr/0012-recommendation-agent.md)). The Spring Boot side is built in `backend/core/.../recommendations/RecommendationAgent.java` (flag `fortis.recommendation.agent.enabled`, off by default); `RecommendationAgentTest` checks that the backend sends exactly `request-analysis-v1.json`. The agent writes text only: it never sets a level, a status or an action outside the template's.

- **Feature flag**, off by default. Off: no call and no `agent_runs` row. Recommendations are exactly today's templates.
- **Where:** in `AnalysisService.run`, after `/v1/value/assess` and **before** the database transaction. The HTTP call is never made inside a transaction. All writes stay in the existing transaction. No new job and no workflow change.
- **What to send:** `request-analysis-v1.json` is the shape.
  - All the user's assessed subscriptions in one request, with `includes_all_subscriptions: true`.
  - **More than 20:** do not call the agent. Every item keeps its template (V1).
  - `price_check: null` until the Java/Python rounding rule is agreed ([ADR 0014](../../adr/0014-agent-chain-handoff-contracts.md) §6). `usage: null` until a usage-coverage policy is approved.
  - Leave out any item Python would refuse, which would otherwise make the whole request a 422: an amount without a currency, a name over 200 characters, or a price the policy marked invalid. Those items keep their template.
  - No user id, e-mail or note is sent. Subscription ids are used only to match the answer; they never reach the model.
- **Timeout:** Python gives Groq 25 s with no retry, so use a read timeout of about 40 s, with its own client.
- **Checks before using an answer**. Anything that fails a check gets the template:
  - for the whole response: `schema_version` is `ai-api-v1`; `request_id` is the one sent; `agent.model_id`, `prompt_version` and `agent_version` are not blank;
  - for each item: the `subscription_id` was sent and appears once; `status` is `VALIDATED`; `action` is `KEEP` or `REVIEW` **and** allowed for the stored level by the backend's own mapping (HIGH and INSUFFICIENT_EVIDENCE → KEEP, MODERATE → KEEP or REVIEW, LOW → REVIEW); `explanation` is not blank and is a reasonable length.
- **Fallback, per item:** the backend stores **today's template** when:
  - the item is `REJECTED` or missing;
  - the call answers 422 or 503 (`errors.json`), times out or cannot connect;
  - the flag is off, or there are more than 20 items.

  The analysis never fails or retries because of the agent.
- **What to store for a validated item:**
  - the action and explanation;
  - `model_version` = `agent.model_id`, `prompt_version` = `agent.prompt_version` (the database requires both together);
  - `agent_run_id`.

  `GET /v1/recommendations` then shows `writtenBy: MODEL`. Templates keep both versions `NULL`.
- **`agent_runs`, one row per item sent:**
  - Why per item: `recommendations.agent_run_id` must reference a run with the same `subscription_id` and `assessment_id`, and `(agent_role, request_id)` is unique. So use for example `request_id = "recommendation:<analysis request id>:<subscription id>"`, role `RECOMMENDATION`, with `analysis_run_id`, `assessment_id` and the agent's versions and latency.
  - Status: `SUCCEEDED` (validated), `REJECTED_BY_VALIDATOR` (`REJECTED`), `FALLBACK_USED` (failed a backend check), `FAILED` / `TIMED_OUT` (no answer; model `unreported`). Never store a prompt or an explanation in `agent_runs`.
- **DRAFT/PRESENTED gate unchanged:** the status still comes only from `PolicyApprovals`, the same for model text and templates. While the value policy is `value-v1-draft`, every recommendation stays `DRAFT`, so users see nothing new.

The explanations in the response fixtures come from a **fake model** scripted by the tests, not from Groq. ADR 0012 still requires one supervised live Groq call before rollout.

## Changing a contract

1. Change the Pydantic model in `ai/service/fortis_ai/api/`.
2. Run `FORTIS_REGENERATE_CONTRACTS=1 python -m pytest tests/test_contract_fixtures.py` in `ai/service` to refresh the response files. Request files are written by hand.
3. Review the diff. A changed response or a new required field is a contract change. Keep it backward-compatible (new fields optional, with the old behaviour as the default), or bump `schema_version` and tell the backend owner.
