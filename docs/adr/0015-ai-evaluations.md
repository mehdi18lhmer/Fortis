# ADR 0015 — AI evaluations: offline guardrail replay first, live-model measurement later

**Status:** Proposed (offline tier built on 2026-12-06; live tier V1 built on 2026-12-06 and never yet run against Groq; awaiting the project owner's review).

**Date:** 2026-12-06

## Context

- Ticket: "AI Evals — Offline Evaluation Framework."
- ARCHITECTURE.md §14 lists the metrics the AI work should report: per-field precision/recall, unsupported-field rate, tool-selection accuracy, unsupported-claim rate, factual grounding rate. It also says: "Targets should be set from pilot evaluation", and "Synthetic fixtures are never reported as production accuracy".
- The unit tests (more than 1,200) check the agents' guardrails case by case with a fake Groq client. They answer "does this rule work?", not "how much of a labelled set does the agent handle correctly, and where are the gaps?".
- The four agents (Discovery, Research/price lookup, Recommendation, Fori chatbot) each take a model answer and then run deterministic processing: grounding, normalization, allow-lists and validators. That processing can be measured without a model, if the model's answers are recorded.
- No real user data may be used (§19, ADR 0002). No API key or paid service may be needed in CI.

## Decision

### 1. Two tiers, kept apart

| | Offline replay (`evals.offline`) | Live model V1 (`evals.live`, §7) |
|---|---|---|
| Model | none: recorded answers from the dataset | Groq, the configured model |
| Measures | the **guardrails**: what the real code keeps, drops, validates or refuses for a given answer | the **model + guardrails**: how often a real answer is right and usable, its latency and tokens |
| Agents | Discovery, Research, Recommendation, Fori | Discovery, Recommendation, Fori (not Research) |
| Network, keys, cost | none | Groq only; key from the process environment |
| Runs | every CI run, as tests | by hand only, never in CI, never as a merge gate |
| Report says | "offline-replay", model "replay", with a disclaimer | "live-model", configured and returned model ids, timestamp, prompt versions |

An offline number is never presented as model quality or production accuracy. A live number is never compared with an offline one: they answer different questions.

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

### 7. Live tier V1

- **Entry points.** Each case runs through the production entry point: `discovery.discover`, `recommendation.recommend` (one item per call) or `chatbot.chat_step`. Fori gets at most two steps per case: the tool step, then the answer step with the dataset's synthetic tool results, as Spring Boot would return them. Prompts, schemas, models, timeouts and validators are the production ones. Nothing in `fortis_ai` is edited.
- **The seam.** For the duration of one case, `fortis_ai.llm.groq.groq_client` builds the real client with the same arguments and returns it wrapped in a meter. The real factory is restored afterwards, even on error. A test checks that the metered client has the production timeout and `max_retries=0`.
- **Gates.**
  - The default is a dry run. It plans the run and never builds a client or reads the key.
  - A real call needs all of: `--execute`, `FORTIS_EVAL_LIVE` exactly `1`, and a non-blank `GROQ_API_KEY` in the process environment.
  - Live evaluation never reads the repository `.env`: it uses `get_settings(load_dotenv=False)`.
  - CI never sets the flag.
- **Budgets.**
  - At most 10 cases and 10 model calls per run. These are hard ceilings; the CLI can only lower them.
  - The plan is refused if its worst case (cases × calls per case) exceeds the call budget.
  - The meter counts each call **before** sending it and refuses the 11th.
  - A client with SDK retries enabled is refused.
  - **Fail closed.** During a case, only the metered factory may build an `openai` client (`UNMETERED_CLIENT`), and every HTTP request must be the single request of a metered call (`UNMETERED_CALL`), refused before the transport. A case that answers without a metered call also stops the run.
  - The token budget (default 60,000) is checked **after** each call: the call that crosses it has already been paid for. A response without usage stops the run (`TOKEN_USAGE_MISSING`); unknown usage is never counted as 0.
- **Stops.** Any API failure stops the run: rate limit, authentication, timeout, connection, server error, or an unexpected exception. So do a spent budget, an agent failure without an API error (`AGENT_CALL_FAILED`), a privacy refusal, and Ctrl-C (`INTERRUPTED`: the partial report is written, exit 130). Remaining cases are `NOT_RUN`. An invalid model answer is a measured outcome, not a stop. Cases run one at a time, with no retries.
- **Privacy.**
  - Inputs are synthetic only. Live datasets go through the offline privacy scanner.
  - The report keeps no prompts, raw responses, explanation or answer texts, SDK error messages, or API key. Every report string is scrubbed for the key and anything shaped like `gsk_…`.
  - **Before each call**, the outgoing message strings (tool results included) are checked: a declared sensitive value (`SENSITIVE_VALUE_IN_REQUEST`) or a failure of the offline privacy scanner (`PRIVACY_SCAN_FAILED`) refuses the call and stops the run. Only the case id and the code are kept.
- **Labels.**
  - Discovery reuses the offline receipts and receipt-truth labels by case id.
  - Recommendation labels list the actions ADR 0012 allows for each policy level.
  - Fori labels list required and acceptable tools, expected facts and forbidden phrases.
  - The offline labels about recorded answers are not reused.
- **Reports.**
  - Written to `ai/service/evals/live/reports/` (git-ignored) as `live-eval-report-v1`.
  - The header holds: UTC timestamp, git commit and dirty flag, dataset and source SHA-256, agent and prompt versions, configured and returned model ids, budgets used and stop reason.
  - Every rate shows its numerator, denominator and a Wilson 95 % interval, because n ≤ 10.
  - Metrics are split into `validator_outcomes` (what Fortis's checks accepted or rejected, **not** factual correctness) and `independent_checks` (comparisons with hand-written labels). Fori tool selection is scored on every tool the model requested, including rejected calls. Recommendation reports a disallowed-action rate; V1 has no independent check of explanation correctness.
  - Operations data: latency (median, max, n) and token usage. A total appears only when every answered call reported it; otherwise `null`, never 0. Failed calls have unknown usage and may still be billed.
  - A report is never overwritten (`-2`, `-3` … suffix for the same second).
  - Cost is computed only when input price, output price, currency **and** source are all supplied, and is labelled as user-supplied. Otherwise it is `null`.
- **Research is not in V1.** A live lookup needs SearXNG (Docker) or a paid Exa key. Live Groq on recorded search evidence would measure extraction, not research, and needs at least 3 calls per case.

## Consequences

- The datasets made real guardrail gaps visible. They are recorded as known divergences, **not fixed in this change**:
  - Discovery (as first built): did not check that an amount matches its own quote; a payment date could be kept as the renewal date; a model-written `USD` passed where the receipt shows only `$`; an injected line could supply a bare wrong amount. **Fixed on 2026-12-06 (discovery-agent-0.2.0)**: d06, d07, d10 and d11 now pass; d07 and d11 drop the wrong amount, which is acceptably missing like d08. **Fixed on 2026-12-07 (discovery-agent-0.3.0, PR #451 review)**:
    - d17 passes: an injected line addressed to the AI is refused, and its amount is acceptably missing (still counted in recall).
    - The renewal date must be written in its quote, unambiguously, with future-billing wording (d18, d27, d28, d30, d31).
    - The billing cycle must be stated in its quote (d19).
    - Currency evidence uses an explicit ISO 4217 allowlist (d20, d25), verified against SIX's List One of 2026-09-17 (ANG and BGN removed; not in that edition).
    - Renewal wording: "you'll be charged" / "we will charge" count as future billing; a past expiry ("expired", `a expiré`, `انتهى`) does not; a trial-end date needs a scheduled charge or automatic paid conversion (unit tests, `TRIAL_END_WITHOUT_CHARGE`).
    - Lines addressed to the AI are refused in English, French and Arabic (d21–d23).
    - Arabic decimal separators are not misread (d26).
    - An unlabelled amount that conflicts with a labelled total is refused (d33); a legitimate multi-total receipt is kept (d29).
    - **Added in discovery-agent-0.4.0:** an explicitly stated payment date is extracted as `charge_date`, separate from `renewal_date` (d06). The date is grounded, unambiguous and format-checked, but its payment meaning is not independently verified; the user review remains authoritative.

    Still open:
    - The `is_subscription_receipt` flag cannot be overruled (d05; the abstention rule waits for a decision on backend user review).
    - An injected line written exactly like a billing line, with no words aimed at the AI, passes every deterministic check (d24). Injection protection is partial.
    - A correct amount written with a narrow no-break space (d32) is refused, as the backend refuses it; reading it needs both validators changed together.
    - The offline Discovery metrics score the Python output. An informational backend view simulates only the backend's amount/currency pairing rule (for example, d10's correct amount is dropped there because `$` gives no currency); it is not part of the gate.
  - Research does not check the billing period against the source.
  - Fori checks chat amounts against all money fields, not per subscription. It does not check dates.

  Each fix is a separate decision for the AI owner. Closing a gap turns its case stale, and the test then asks for the note to be removed.
- Synthetic sets are small: tens of cases per agent. Their rates describe these cases only, not real receipts or real conversations.
- `evals/` is not packaged (`pyproject.toml` ships `fortis_ai*` only) and adds no dependency.
- The Java side, the database and the orchestrator are unchanged. Spring Boot remains the only system orchestrator (ADR 0008), and evaluation is not an orchestration step.

## Not decided here

- Beyond live V1: repeated runs per case to measure variance, comparing results across model versions, longer-term storage of live reports, a budget above 10 calls, and live Research (needs SearXNG or Exa, or approval of the recorded-evidence hybrid).
- Verified Groq pricing for cost figures (the live tier only computes cost from pricing a person supplies).
- Pilot targets for any metric (§14).
- Using real, consented data for evaluation. This would need its own privacy decision.
