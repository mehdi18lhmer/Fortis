# Contract fixtures: `ai-api-v1` (Spring Boot ↔ Python AI service)

One versioned source for the JSON that crosses the private boundary (ARCHITECTURE.md §11.2, §21.5). The Python service's tests check every file here (`ai/service/tests/test_contract_fixtures.py`). The backend's integration tests can load the same files, so both sides test against one example of each message.

**All data here is SYNTHETIC.** There are no real users and no real offers. For example, "80 MAD" for Netflix Standard is **not** a real price. Every id is `00000000-0000-4000-8000-…`. There are no e-mail addresses, tokens or keys; a test enforces this.

| File | Endpoint | What it shows |
|---|---|---|
| `research-lookup/request.json` → `response-completed.json` | `POST /v1/research/lookup` | One verified official price; one model claim dropped because its quote was not in the search results |
| `research-lookup/request-unsupported-provider.json` → `response-provider-not-supported.json` | same | A provider with no official domain: no search, `agent: null` |
| `recommendations-generate/request-whole-set.json` → `response-whole-set.json` | `POST /v1/recommendations/generate` | All the user's subscriptions (`includes_all_subscriptions: true`), with a verified `price_check`; one item `VALIDATED`, one `REJECTED` (the backend stores its template for it) |
| `recommendations-generate/request-follow-up-batch.json` | same | A batch or follow-up (`includes_all_subscriptions: false`): no monthly total reaches the model; unknown usage stays `null` |
| `errors.json` | both | Every status and `detail` code, and what the backend should do with it |
| `manifest.json` | — | Index of the files above (endpoint, request or response, expected status) |

## Rules for the backend

- Send exactly the request shapes. Requests refuse unknown fields (`extra = forbid`) and answer 422 without echoing the input.
- Response fixtures are what the real route returns. Only `agent.latency_ms` varies (set to `0` here).
- Money is a decimal string (`"110.0000"`, `"11"`), never a float. `null` is not `0`.
- `price_check.difference` is the absolute difference rounded to 2 decimals, as `PriceComparison.plain` writes it. **Open decision:** for a non-zero difference below 0.005 the two sides disagree. See [ADR 0014](../../adr/0014-agent-chain-handoff-contracts.md) and `ai/service/tests/test_price_check_contract.py`.
- `includes_all_subscriptions`: send `true` only when `items` are all of this user's subscriptions in this analysis run (at most 20). Otherwise leave it out or send `false`.

## Changing a contract

1. Change the Pydantic model in `ai/service/fortis_ai/api/`.
2. Run `FORTIS_REGENERATE_CONTRACTS=1 python -m pytest tests/test_contract_fixtures.py` in `ai/service` to refresh the response files. Request files are written by hand.
3. Review the diff. A changed response or a new required field is a contract change. Keep it backward-compatible (new fields optional, with the old behaviour as the default), or bump `schema_version` and tell the backend owner.
