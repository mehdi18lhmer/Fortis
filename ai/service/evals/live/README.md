# Fortis AI evaluations — live tier V1

ADR: [`docs/adr/0015-ai-evaluations.md`](../../../../docs/adr/0015-ai-evaluations.md) §7. Offline tier: [`../README.md`](../README.md).

## What this measures, and what it does not

- **Measures:** how the **real Groq model plus Fortis's validators** handle a few synthetic, labelled cases, through the production entry points:
  - `discovery.discover`;
  - `recommendation.recommend`;
  - `chatbot.chat_step`.

  It also reports latency and token usage.
- **Agents:** Discovery, Recommendation and Fori. **Research is not in V1**: it needs SearXNG (Docker) or a paid Exa key.
- **Does not measure:**
  - production accuracy;
  - real user data;
  - variance across runs;
  - anything comparable to the offline guardrail scores, which replay recorded answers.

  A live run is one model version at one moment, with n ≤ 10.

## Safety: what stops a paid call

| Control | How |
|---|---|
| Dry run by default | Without `--execute` the runner only plans. It never builds a client or reads `GROQ_API_KEY`. |
| Explicit opt-in | A real call needs **all** of: `--execute`, `FORTIS_EVAL_LIVE=1` (exactly), and a non-blank `GROQ_API_KEY` in the **process environment**. The repository `.env` is never read here. |
| Case and call ceilings | At most **10 cases** and **10 model calls** per run. The CLI can lower them, never raise them. A plan whose worst case exceeds the call budget is refused before anything runs. |
| Counted before sending | The meter counts every call before it reaches the SDK and refuses the 11th. A client with SDK retries enabled is refused. |
| Fail closed | During a case, `openai.OpenAI` can be built only by the metered factory (`UNMETERED_CLIENT`), and every HTTP request must be the one request of a metered call (`UNMETERED_CALL`), refused before the transport. A case that answers without a metered call also stops the run (`UNMETERED_CALL`). |
| Privacy before sending | Each outgoing request is checked **before** it is sent: a declared sensitive value (`SENSITIVE_VALUE_IN_REQUEST`) or a failure of the dataset privacy scanner on any message string, tool result included (`PRIVACY_SCAN_FAILED`), refuses the call and stops the run. Only the case id and code are kept. |
| Token budget | Default 60,000 (`--max-total-tokens`). **Checked after each call**: the call that crosses it has already been paid for, and the next one is refused. A response without token usage stops the run (`TOKEN_USAGE_MISSING`), because the budget could not be enforced. |
| Stops | Any API failure stops the run: rate limit, authentication, timeout, connection, server error, or an unexpected error. So does an agent failure without an API error (`AGENT_CALL_FAILED`) and Ctrl-C (`INTERRUPTED`, partial report still written). Remaining cases are `NOT_RUN`. One case at a time, no retries, nothing in the background. |
| CI | Never runs live. CI never sets `FORTIS_EVAL_LIVE`. The tests replace the SDK's HTTP layer and block sockets. |

## Run it

From `ai/service`:

```bash
python -m evals.live.run --agent discovery                        # dry run: shows cases and worst-case calls
python -m evals.live.run --agent chatbot --cases cl01,cl03        # dry run of a smaller plan

# real run: only when you mean it (uses your Groq quota)
export GROQ_API_KEY=...                                           # in the process environment, not .env
FORTIS_EVAL_LIVE=1 python -m evals.live.run --agent discovery --cases d01,d02,d11,d12 --execute
```

- **Optional cost**, only with prices you supply. All four flags are required:

  ```bash
  ... --execute --price-input-per-mtok <INPUT_PRICE> --price-output-per-mtok <OUTPUT_PRICE> \
      --price-currency <CURRENCY> --price-source "<where you read the prices, and when>"
  ```

  Fill these in from a pricing source you have checked; Fortis has no built-in prices. Without the flags the report says `cost: null, "no pricing supplied"`.
- **Exit codes:** 0 done (or dry run); 2 refused (plan or gate); 3 stopped early (see `stop_reason`); 130 interrupted (Ctrl-C), after writing the partial report.

## Cases

| Agent | File | Cases | Calls per case | Label |
|---|---|---|---|---|
| Discovery | `datasets/discovery.live.v1.json` | 12 (reuse offline receipts by id) | 1 | what the receipt states (offline `label.is_subscription`, `label.fields`) |
| Recommendation | `datasets/recommendation.live.v1.json` | 8 (4 offline items + 4 new) | 1 | actions ADR 0012 allows for the policy level |
| Fori | `datasets/chatbot.live.v1.json` | 6 | ≤ 2 (tool step, answer step) | required/acceptable tools, expected facts, forbidden phrases |

With no `--cases`, the runner takes the first cases that fit both limits: 10 Discovery, 8 Recommendation or 5 Fori.

## Reading a report

Reports are written to `evals/live/reports/<UTC>Z-<agent>.json`. A report is never overwritten: a second run in the same second gets `-2`, `-3`, …. The folder is git-ignored and nothing in it is committed.

- **Header:** `tier: live-model`, timestamp, git commit and dirty flag, dataset and source SHA-256, agent and prompt versions, configured and **returned** model ids, budgets used, `stop_reason`.
- **Cases:** planned, evaluated, stopped, not run. **Evaluated** means the model answered, validly or not. Stopped and not-run cases are operational and are excluded from quality denominators.
- **Every rate** is `{value, numerator, denominator, wilson95}`. With n ≤ 10 the interval is wide: read it.
- **Metrics come in two sections**, never mixed:
  - `validator_outcomes`: what Fortis's own checks did with the model's answers. **Accepted by the validator is not the same as correct**: it means no check found a problem.
  - `independent_checks`: comparisons with hand-written labels. These are the only correctness claims.

| Agent | `validator_outcomes` | `independent_checks` |
|---|---|---|
| Discovery | invalid-output rate; share of proposed fields dropped by the checks | field precision and recall against the receipt (an invalid answer counts its stated fields as missed); subscription-decision accuracy |
| Recommendation | accepted / rejected by the validator; **disallowed-action rate** (the model proposed an action the level does not allow, `ACTION_NOT_ALLOWED`); unsupported-claim rate; invalid-output rate; rejection-reason counts | the policy's allowed actions for the item equal the ADR 0012 label. **No independent check of explanation correctness** (`explanation_correctness: null`). |
| Fori | answers accepted by the validator; ungrounded-answer rejections; cases needing more rounds; invalid-output rate; tool calls dropped by the checks | tool-selection accuracy, scored on **every tool the model requested**, including calls the checks rejected; expected facts present (numbers compared by value: `80.00` matches `80`, `158,99` matches `158.99`); forbidden phrases used |

- **Operations:** calls, per-call latency (median, max, n), tokens, privacy refusals (case id and code only). A token total appears only when every answered call reported it; otherwise it is `null`, never a partial sum or 0. **Failed calls** (timeouts, errors) have unknown token usage and may still be billed by the provider. Cost appears only with supplied pricing, covers answered calls only, and is `null` when any usage is unknown.
- **Never in a report:** prompts, raw responses, explanation or answer texts, SDK error messages, the API key. Report text is scrubbed for the key and anything shaped like `gsk_…`.

## Limitations

- **Tiny samples.** At most 10 cases per run, one run each: wide intervals, and no measure of run-to-run variance.
- **Model variability.** Fori runs at temperature 0.2; a rerun can differ. A report describes one model version at one moment.
- **Synthetic data only.** Rates describe these cases, not real receipts or conversations. Synthetic inputs are still sent to Groq and fall under its data retention.
- **Validator acceptance is not correctness.** Most live signals say what Fortis's checks accepted; only `independent_checks` compare with labels.
- **Token budget can overshoot by one call** (checked after each call). Failed calls may be billed with unknown usage.
- **The guards assume one case at a time in one process**, which is how the runner works.
- **Never run against the real API yet.** V1 is tested end to end only with a mocked HTTP layer.

## Files

| File | Role |
|---|---|
| `run.py` | CLI, gates, exit codes, summary |
| `runners.py` | Live datasets, plan and budget check, one runner per agent |
| `meter.py` | Metered client: budgets, privacy refusal, usage, latency, error class, factory seam and fail-closed guards |
| `report.py` | Metrics with Wilson intervals, operations, cost, scrubbing, writing |
| `datasets/*.live.v1.json` | Live cases (synthetic) |
| `reports/` | Git-ignored output |
