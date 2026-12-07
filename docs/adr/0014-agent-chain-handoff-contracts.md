# ADR 0014 — Agent chain handoff contracts: what the AI service guarantees, what the backend runs

**Status:** Proposed (AI side built on 2026-12-06; no automatic chain is implemented; awaiting the project owner's and the backend owner's review).

**Date:** 2026-12-06

## Context

- Ticket: "Workflow Automation: more automatic chaining between agents."
- ARCHITECTURE.md §3.6 and ADR 0008 put the orchestrator in Spring Boot. It decides the triggers, the order of steps, idempotency, retries, persistence and audit. In `workflows-v1` no two jobs are chained automatically.
- Ownership:
  - The AI owner owns the Python agents, their contracts and validators.
  - The backend owner owns Spring Boot workflows, schedulers, the outbox, the database and migrations.
- Python cannot run a chain by itself. It has no database (§19.3), so it cannot know when research finished, which users it affects, or whether a step already ran. A Python orchestrator would duplicate the Spring Boot one, so this ADR does not add one.
- The planned chains reuse two endpoints that already exist:
  - `POST /v1/research/lookup` (ADR 0007);
  - `POST /v1/recommendations/generate` (ADR 0012).
- A review of those endpoints against automatic use found three problems:
  - **A lookup had no overall time limit.** Each Groq call could wait 40 s and was retried twice by the SDK, over up to 5 loop calls plus the extraction, searches (10 s each) and page fetches (10 s each). The backend gives up after 150 s and its worker retries. The first attempt kept running and paying for calls nobody would read, alongside the retry. Automatic triggers would make this more frequent.
  - **The monthly total could be a partial sum.** `generate()` added up the items of the request. A request holds at most 20 items, so a user with more subscriptions needs several requests, and a follow-up may send only the subscriptions it concerns. The model then got a "monthly total" that was a partial sum.
  - **The two sides round the price comparison differently.** See "Open decision" below.
- There was no shared contract file for these two endpoints (§21.5).

## Decision

### 1. No Python orchestrator

The Python endpoints stay stateless steps. Triggers, ordering, idempotency keys, retries with backoff, caps, loop prevention, persistence and `workflow_runs` records all stay in Spring Boot (ADR 0008).

### 2. Price lookup time budget (built)

- One budget per lookup: `RESEARCH_LOOKUP_DEADLINE_SECONDS`, default **120 s**, allowed range 10–140 s. It sits below the backend's `fortis.research.lookup-timeout` of 150 s. See `fortis_ai/agents/deadline.py`.
- Checkpoints before each blocking step:
  - a Groq call needs at least 5 s left, and its timeout is the time left, at most 40 s;
  - a search round needs 10 s (or the tool's own timeout) for each search it asks for;
  - a page fetch needs 10 s.
- With too little time left, the lookup stops with HTTP 503 `LOOKUP_DEADLINE_EXCEEDED`. A call cut short by its capped timeout returns the same code. The backend reduces any 503 to `AI_HTTP_503` and retries it with its existing backoff, so the backend needs no change.
- The lookup's Groq client has its **SDK retries turned off**. Each SDK retry would start a new full timeout and break the budget. A failed call now returns 503 at once, and the backend's worker retries it (ResearchWorker: 3 attempts, 1-minute backoff). Groq's own 429 retry-after is no longer honoured inside one request.
- Each web request has its own 10 s timeout: SearXNG, page fetches and Exa. Fortis sets Exa's (`tools/web_search.EXA_TIMEOUT_SECONDS`) because exa-py's default is 600 s, which would outlast both the budget and the backend's 150 s. The budget counts the search tool's timeout for each search in a round.
- **Not a hard limit, and not an end-to-end deadline.** A step that has already started is not interrupted: Python cannot safely cancel a blocking socket call. A step can overrun because:
  - every timeout involved (urllib for SearXNG and pages, `requests` for Exa, httpx for Groq) applies to connecting and to each read, not to a whole request, so a server that trickles its answer can take longer;
  - DNS resolution is not covered.
- **Web-server queue time is not counted.** The budget starts when the request handler runs. Time spent before that (on the network, or waiting for a free worker thread: FastAPI runs this route in its thread pool) counts against the backend's 150 s but not against the budget.
- The 30 s margin below 150 s is for these overruns and a short queue wait. It is not a guarantee.
- A deadline never produces a partial answer. An unread page would leave an official price unverified, and "no verified price" is cached for a day (ADR 0007).

#### Call budgets for every agent endpoint (built, 2026-12-06)

Each agent makes **one** Groq attempt per request, with its **SDK retries off**. Its timeout leaves at least 5 s below the backend's HTTP read timeout for that endpoint. The backend already retries or falls back. An SDK retry only kept calling Groq, and paying for it, after the backend had stopped waiting. For Discovery, the worker's own retry then started a second extraction while the first was still running.

| Endpoint | Python Groq timeout | SDK retries | Backend read timeout (unchanged) | Backend on failure |
|---|---|---|---|---|
| `/v1/discovery/extract` | 25 s (`discovery.TIMEOUT_SECONDS`) | 0 (was 2, with 30 s) | 30 s `fortis.ai.timeout` | `DiscoveryWorker` retries with backoff |
| `/v1/chat/step` | 15 s (`chatbot.TIMEOUT_SECONDS`) | 0 (was 2, with 20 s) | 20 s `fortis.chat.step-timeout` (45 s per message) | fallback answer |
| `/v1/research/lookup` | at most 40 s per call, inside the 120 s budget | 0 | 150 s `fortis.research.lookup-timeout` | `ResearchWorker` retries |
| `/v1/recommendations/generate` | 25 s | 0 | 40 s `fortis.recommendation.agent.timeout` | per-item template |

- These are **limits per attempt, not end-to-end deadlines.** The SDK applies the timeout to each phase of a request: connecting, each read, writing, and waiting for a connection from its pool. A server that keeps sending slowly can take longer, DNS is not covered, and time queued in the web server before the handler runs is not counted. Only the research lookup also has a budget with checkpoints across several calls (above).
- Failures keep their codes: `LLM_CALL_FAILED` for a timeout, a rate limit (429) or a server error. Prompts, schemas, model settings, outputs and validation do not change.
- **Trade-off:** a short Groq outage or rate limit is no longer retried inside one request. Discovery waits for the worker's next attempt; chat shows its fallback answer. Groq's `retry-after` is no longer honoured inside one request.
- Whether 25 s and 15 s are long enough for real receipts and questions has not been measured. A supervised live run should check latency before rollout.
- `tests/test_agent_call_budgets.py` checks this through the real entry points and the real OpenAI SDK, with only the network replaced. It reads the backend's timeouts from `application.properties` and the Java clients, without changing them. If the backend lowers a timeout, the test fails.

### 3. Monthly totals only for a confirmed whole set (built)

- `POST /v1/recommendations/generate` takes an optional `includes_all_subscriptions` field: a strict boolean, default `false`.
- The `monthly_total_same_currency` fact reaches the model only when the field is `true` and every subscription could be counted. One subscription is never shown as a total.
- Requests without the field are still accepted. They now get no total: this is the safe direction, and the backend does not call this endpoint yet.
- The validators already reject a total that is not a fact (`UNGROUNDED_AMOUNT`, `FACT_NOT_AVAILABLE`).

### 4. Shared contract fixtures (built)

- `docs/contracts/ai-api-v1/` holds synthetic request, response and error examples for both endpoints.
- Every response file is exactly what the real route returns with a fake model (`ai/service/tests/test_contract_fixtures.py`).
- The backend's integration tests can load the same files.

### 5. Handoff contracts for the planned chains (NOT implemented; backend-owned execution)

| | A. Renewal → official price check | B. Price check done → new recommendation | C. New usage → new recommendation |
|---|---|---|---|
| Trigger (backend) | Daily: renewal within the window, date not `ESTIMATED`, subscription active, user not deleted | Lookup `COMPLETED` with ≥ 1 verified price | Usage upload accepted |
| Sequence (backend) | Existing `PRICE_CHECK` workflow and `ResearchWorker` | Follow-up `ANALYSIS` run per affected user → analysis → value policy → `/generate` with `price_check` | `ANALYSIS` (debounced) → `/generate` with `usage` |
| Python input | Lookup request (provider + country only) | `/generate` request; `includes_all_subscriptions: true` only for the whole set | `usage{active_days, window_days, coverage}`; unknown stays `null` |
| Python guarantees | Time budget (§2); 503 codes in `errors.json`; never user data to search or Groq | Per-item `VALIDATED`/`REJECTED`; 503 = keep templates; no ids to Groq; draft-policy gate untouched | Usage claims need `ADEQUATE_FOR_WINDOW`; absolute claims are refused |
| Failure → backend | 503: retry with backoff (existing). 422: final | 503/422: templates for that request; a `REJECTED` item: template for that item; the analysis never fails because of the LLM | Same as B |
| Duplicates and loops (backend) | One queued lookup per provider + country; freshness 7 d / 1 d; system checks do not use the user's quota; daily cap | Key per lookup and user; `analysis_runs UNIQUE(user_id, request_id)`; analysis never starts research; one level of follow-ups | Key per user per day |
| Depends on | Backend scheduler, flag and cap | Java integration of the Recommendation Agent (ADR 0012); the rounding decision below | An approved coverage policy (ADR 0011); value policy and analysis inputs |
| Owner | Backend | Backend (+ AI: contract fixtures, validators) | Team decision, then backend |

### 6. Open decision: rounding in the price comparison

- **Today:**
  - The backend (`PriceComparison.compare`) picks `SAME` / `YOU_PAY_MORE` / `YOU_PAY_LESS` from the sign of the **exact** difference, and sends `difference` = |exact| rounded to 2 decimals (half up).
  - The AI service (`recommendation_wire._check_comparison`) recomputes the result from the **rounded** difference, and refuses the item if it differs.
- **Where they disagree:** only for a non-zero difference whose absolute value is below 0.005. Example: you pay 59.001 and the official price is 59.00. The backend sends `YOU_PAY_MORE` with `difference: "0"`; Python expects `SAME`.
  - Both money columns are `NUMERIC(19,4)`, so this can happen, mainly with 3-decimal currencies such as TND.
  - It never happens when both amounts have at most 2 decimals; a test checks this.
- **API consequence today:** the item fails validation, so the **whole request** gets HTTP 422 and every item in it falls back to the template.
- **Decision needed (backend owner + AI owner), one of:**
  1. **Both decide from the rounded difference** (recommended). The backend picks the result after rounding to 2 decimals, so 59.001 vs 59.00 is `SAME`, difference `"0"`. Backend change: one line. Python: none. The app's price-check view would show "same price" for differences below half a cent.
  2. **Both decide from the exact difference.** Python accepts `YOU_PAY_MORE` with difference `0.00`. The model could then see "you pay 0.00 MAD more", which reads badly and needs a validator change.
  3. **The backend omits `price_check`** (sends `null`) when the exact and rounded results differ. No rule changes, and those rare items lose the price fact.
- Until this is decided, neither rule changes. `ai/service/tests/test_price_check_contract.py` reproduces the gap and will show when a rule changes.

## Consequences

- No automatic chain exists yet. This ADR makes the AI side ready for chains A and B and states what the backend must provide.
- A slow lookup now ends with a clear 503 code instead of running past the backend's timeout. It can still overrun its budget by one blocking step (§2).
- Lookups no longer retry Groq inside the request; the backend's job retries take over. This is one more retry path to watch on Groq rate limits.
- A backend that sends many subscriptions over several requests gets no monthly totals in the explanations, which is correct. A user with up to 20 subscriptions sent in one request with `includes_all_subscriptions: true` gets them.
- A new error code `LOOKUP_DEADLINE_EXCEEDED`. ADR 0007's list of 503 codes is extended by this ADR.

## Tests

- `ai/service/tests/test_agent_call_budgets.py`: through the real entry points and the real OpenAI SDK, with only the network replaced:
  - Discovery and chat send one request, with 25 s and 15 s timeouts;
  - a timeout, connection timeout, 429 or 503 is not retried and keeps `LLM_CALL_FAILED`;
  - the request bodies are unchanged;
  - the Research and Recommendation clients are unchanged;
  - each timeout plus 5 s fits inside the backend's read timeout, read from `application.properties`.
- `ai/service/tests/test_research_deadline.py`: fake clock, no sleeping. Covers:
  - the capped per-call timeouts;
  - each step refused without enough time (Groq call, search round, page fetch, page read while checking);
  - a call cut short by its timeout reported as the deadline;
  - other failures keep their codes;
  - production wiring (SDK retries off, configured budget);
  - configuration bounds;
  - the API 503.
- `ai/service/tests/test_recommendation_agent.py`, `test_api_recommendation.py`: covers:
  - totals only for a confirmed whole set;
  - batches and single-item follow-ups get none;
  - a total claim without the fact is rejected, and the same claim is validated for a confirmed set;
  - strict boolean;
  - old requests still accepted.
- `ai/service/tests/test_price_check_contract.py`: covers:
  - the rounding gap, reproduced with a test-only copy of the Java rule;
  - every 2-decimal pair agrees.
- `ai/service/tests/test_contract_fixtures.py`: covers:
  - fixtures valid and equal to the live output;
  - manifest complete;
  - no personal data or secrets;
  - error codes and code agree.
