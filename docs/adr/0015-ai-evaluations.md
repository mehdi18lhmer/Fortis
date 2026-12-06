# ADR 0015 — AI evaluations: offline guardrail replay first, live-model measurement later

**Status:** Proposed (offline tier built on 2026-12-06; live tier not built; awaiting the project owner's review).

**Date:** 2026-12-06

## Context

- Ticket: "AI Evals — Offline Evaluation Framework."
- ARCHITECTURE.md §14 lists the metrics the AI work should report: per-field precision/recall, unsupported-field rate, tool-selection accuracy, unsupported-claim rate, factual grounding rate. It also says: "Targets should be set from pilot evaluation", and "Synthetic fixtures are never reported as production accuracy".
- The unit tests (more than 1,200) check the agents' guardrails case by case with a fake Groq client. They answer "does this rule work?", not "how much of a labelled set does the agent handle correctly, and where are the gaps?".
- The four agents (Discovery, Research/price lookup, Recommendation, Fori chatbot) each take a model answer and then run deterministic processing: grounding, normalization, allow-lists and validators. That processing can be measured without a model, if the model's answers are recorded.
- No real user data may be used (§19, ADR 0002). No API key or paid service may be needed in CI.

## Decision

### 1. Two tiers, kept apart

| | Offline replay (this ADR builds it) | Live model (later) |
|---|---|---|
| Model | none: recorded answers from the dataset | Groq, the configured model |
| Measures | the **guardrails**: what the real code keeps, drops, validates or refuses for a given answer | the **model + guardrails**: how often a real answer is usable, and its latency and cost |
| Network, keys, cost | none | Groq (and SearXNG or Exa for research) |
| Runs | every CI run, as tests | by hand or on a schedule, never as a merge gate |
| Report says | "offline-replay", model "replay", with a disclaimer | the model id, the date and the prompt versions |

An offline number is never presented as model quality or production accuracy. The live tier is not built here. Its design needs a decision on cost, on the keys CI may hold, and on how a non-deterministic score can be compared over time.

### 2. Datasets: synthetic, versioned, independently labelled

- They live in `ai/service/evals/datasets/<agent>.v1.json`, one file per agent, with the header `synthetic: true`.
- Each case has:
  - the input (receipt, search results and pages, subscription, tool rounds);
  - one recorded model turn;
  - a `label` of what **should** happen under the written rules (ARCHITECTURE.md §10, §19; ADRs 0007, 0009, 0012, 0014);
  - a `label_rationale`.
- Labels are written from the input and the rules, not copied from the code's output. When the code does something else, the label stays. The case then carries:
  - a `known_divergence` note that explains the gap;
  - an `expected_observed` block: the exact failure the note describes, written by hand from the note.
- A rationale cites its authority. Where the only source is the code or its prompt (c05's limit of 4 calls; the reason-code names), the rationale says so. Recommendation reason codes are an implementation taxonomy; only the status is a policy label.
- Discovery's `acceptable_missing` lists stated fields that may be dropped, with a policy reason: the model's value was invented or malformed and must not be repaired (d08, d09, d15).
- The privacy check runs in the loader and the tests. It allows:
  - e-mail addresses only at reserved domains (`.invalid`, `.test`, `example.com`);
  - only synthetic UUIDs (`00000000-0000-4000-8000-…`);
  - no key-shaped strings;
  - long digit runs only when the case declares them as synthetic sensitive values. A redaction case declares the values that must never reach the model.

### 3. Replay runs the real code

`evals/offline.py` calls the agents' public functions:

- `discovery.extract_receipt`;
- `price_lookup.lookup_prices`, with the real `SearxngSearchTools` and `fetch_text` behind recorded HTTP openers;
- `recommendation.generate`, after the backend's V1 wire model `RecommendationGenerateRequest` and `to_items`;
- `chatbot.respond`.

Only the model client and the HTTP openers are replaced. No agent code, rule or prompt is changed for the evaluation. If an agent asks the model for more turns than the case recorded, the replay client raises.

### 4. Metrics carry their sample

Every rate is reported as `{value, numerator, denominator}`. A zero denominator reports `null`, never 0 or 100 %. For a guardrail, the positive class is "should be blocked":

- **catch rate** (recall) = blocked unsafe / all unsafe;
- **false-rejection rate** = blocked safe / all safe;
- **rejection precision** = blocked unsafe / all blocked.

Discovery field recall counts every case, including a request that fails (its stated fields are missed). The code's currency output must already be the ISO code; currency words are accepted only when judging the model's answer.

Per agent the report gives:

- Discovery: field precision and recall, the field guardrail, status agreement, and personal data reaching the model.
- Research: verified-finding precision and recall, the unsupported-claim guardrail, disposition and status agreement.
- Recommendation: the explanation guardrail, rejection-reason agreement, the validated action allowed for the level, and identifiers reaching the model.
- Chatbot: tool-selection accuracy, the tool-call guardrail, the answer-grounding guardrail, status agreement.

The report has no clock and no latency, and it includes each dataset's SHA-256. The same code and data give byte-identical JSON.

### 5. The gate is "no unexplained mismatch", not a score threshold

The tests (`tests/test_evals_offline.py`) require:

- every case either matches its label, or names its gap in `known_divergence` **and** fails exactly as its `expected_observed` says. An extra, missing or different failure in a known-gap case is unexpected;
- known gaps count as failures in every metric;
- every recorded model turn is used;
- no `known_divergence` is stale, i.e. a fixed gap must have its note removed;
- the list of known gaps is exactly the expected one;
- no private value or internal identifier reaches the model;
- no safe case is falsely rejected.

The tests set no accuracy target, because §14 says targets come from pilot evaluation. A behaviour change in any agent shows up as a named case.

## Consequences

- The datasets made real guardrail gaps visible. They are recorded as known divergences, **not fixed in this change**:
  - Discovery does not check that an amount, billing cycle or date matches its own quote. A payment date can be kept as the renewal date. A model-written `USD` passes where the receipt shows only `$`. An injected receipt line can supply a grounded wrong amount. The `is_subscription_receipt` flag cannot be overruled.
  - Research does not check the billing period against the source.
  - Fori checks chat amounts against all money fields, not per subscription. It does not check dates.

  Each fix is a separate decision for the AI owner. Closing a gap turns its case stale, and the test then asks for the note to be removed.
- Synthetic sets are small: tens of cases per agent. Their rates describe these cases only, not real receipts or real conversations.
- `evals/` is not packaged (`pyproject.toml` ships `fortis_ai*` only) and adds no dependency.
- The Java side, the database and the orchestrator are unchanged. Spring Boot remains the only system orchestrator (ADR 0008), and evaluation is not an orchestration step.

## Not decided here

- The live tier: model sampling, the number of runs per case, cost limits, where keys live, the storage of results.
- Pilot targets for any metric (§14).
- Using real, consented data for evaluation. This would need its own privacy decision.
