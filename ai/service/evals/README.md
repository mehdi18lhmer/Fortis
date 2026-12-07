# Fortis AI evaluations — offline tier

ADR: [`docs/adr/0015-ai-evaluations.md`](../../../docs/adr/0015-ai-evaluations.md)

## What this measures, and what it does not

- **Measures:** the **guardrails** of the four agents (Discovery, Research/price lookup, Recommendation, Fori chatbot). Each case gives the real agent code one recorded model answer. The evaluation compares what the code keeps, drops, validates or refuses with a hand-written label of what *should* happen.
- **Does not measure:**
  - how good a real Groq model's answers are;
  - how often a real model produces a safe answer;
  - latency or cost.

  That is the live tier ([`live/README.md`](live/README.md)): opt-in, never in CI, and its numbers are not comparable to these.
- **Not production accuracy:** every case is synthetic. A rate describes the listed cases only (ARCHITECTURE.md §14).

No API key, no network, no cost. `pip install -e ".[test,agents,api]"` is all it needs.

## Run it

From `ai/service`:

```bash
python -m evals.offline                       # summary, all agents
python -m evals.offline --agent discovery     # one agent (repeatable)
python -m evals.offline --json                # full deterministic report (per-case rows included)
python -m evals.offline --strict              # exit 1 on an unexplained mismatch or a privacy leak

python -m pytest -p no:cacheprovider tests/test_eval_metrics.py tests/test_eval_datasets.py tests/test_evals_offline.py
```

The tests also run in the normal suite and in CI.

## Reading the report

- Every rate is printed as `value (numerator/denominator)`, for example `80.0% (4/5)`. A rate with no sample shows `n/a (0/0)`. Always read the denominator: 1 of 1 is not 100 % of anything meaningful.
- **Guardrail metrics.** The positive class is "should be blocked", meaning an unsupported field, an unsafe explanation, a disallowed tool call or an ungrounded answer.
  - `catch rate` = blocked unsafe / all unsafe. A low value means unsafe answers get through.
  - `false rejection` = blocked safe / all safe. A high value means good answers are thrown away and the user gets a fallback.
  - `rejection precision` = blocked unsafe / all blocked.
- **Discovery `fields`.**
  - Precision = correct kept fields / kept fields.
  - Recall = correct kept fields / fields the receipt states, over **every** case. A request that fails (d16, invalid model output) keeps nothing, so its stated fields count as missed.
  - A correctly dropped bad field lowers recall: the user has to enter it. That is the intended trade. Such a case still matches its label only if the label lists the field in `acceptable_missing` (today: d08 amount, d09 merchant and d15 amount, where the model's value was invented or malformed and must not be repaired).
  - A kept currency must already be the ISO code (`MAD`, not `DH`). The evaluation accepts currency words only when it judges what the *model* meant.
- **Research.**
  - `verified_precision` = findings marked *verified* that deserve it / all marked verified.
  - `verified_recall` = deserved verifications that happened / all deserved.
- **Recommendation.** `rejection_reason_agreement` checks that a rejected suggestion names at least one of the safety categories the label expects. The rejected explanation is never shown; the backend uses its template.
- **Chatbot.** `tool_selection_accuracy` checks that the calls that survive the checks are exactly the expected set. It scores the checks on a recorded turn, not the model's own choice of tools.
- **`matching label`.** Cases where the code did what the label says. **Known gaps are failures**: they are never counted as matching. Every case in the JSON report has a `verdict`:
  - `PASS`.
  - `KNOWN_GAP`: the case fails, and its `observed` result equals its hand-written `expected_observed` block exactly. The summary prints each one with its full `known_divergence` explanation; the JSON keeps the text.
  - `KNOWN_GAP_CHANGED`: the case has a note but fails in any other way (an extra, missing or different failure). Reported as unexpected; `--strict` fails.
  - `UNEXPECTED`: fails with no note. A regression or a wrong label. `--strict` fails.
  - `STALE_KNOWN_GAP`: the gap was fixed. `--strict` fails until the note and `expected_observed` are removed.
- **Rejection reasons are an implementation taxonomy.** A Recommendation label's *status* is the policy judgement. Its `reasons_any` uses the rules module's reason codes, so it only checks that a rejection lands in a plausible category. r25 shows the difference: its category list was widened after the first run (its rationale explains why); its status was not.

## The gate

`tests/test_evals_offline.py` sets **no score threshold** (§14: targets come from pilot evaluation). It fails when:

- a case disagrees with its label and has no `known_divergence`;
- a known-gap case fails in any way other than its exact `expected_observed` result;
- a recorded model turn is left unused;
- a `known_divergence` is stale, i.e. the gap was fixed: remove the note;
- the list of known gaps changes;
- a private value or internal identifier reaches the model;
- a safe case is falsely rejected;
- two runs give different reports.

## Adding a case

1. Write the input and the model answer you want to test.
2. Write the `label` from the input and the rules (ARCHITECTURE.md §10, §19; ADRs 0007, 0009, 0012), **before** running it. Add a `label_rationale`.
3. Run `python -m evals.offline --agent <agent>`. If the case does not match its label:
   - if the code is right and the label is wrong, fix the label and say why in the rationale;
   - if the code has a gap, keep the label, set `known_divergence` to one or two sentences, and write `expected_observed`: the exact failure the note describes, **written by hand from the note**, never pasted from the report. If the run then shows a different failure, investigate. Update `KNOWN_GAPS` in `tests/test_evals_offline.py`.
   - if the field is dropped because the model's value was invented or malformed, add it to `acceptable_missing` only with a policy reason in the rationale.
   - cite the authority (an ARCHITECTURE.md section or an ADR). If the only source is the code or its prompt, say so in the rationale.
4. Synthetic data only (the loader also scans the shared `items` and `tool_results` blocks):
   - e-mail addresses at `example.invalid`, `*.test` or `example.com`;
   - ids starting `00000000-0000-4000-8000-`;
   - no keys;
   - long digit runs only when listed in `synthetic_sensitive_values`.

   The loader refuses anything else.

## Files

| File | Role |
|---|---|
| `offline.py` | Runs each dataset through the real agent, computes metrics, builds the report, CLI |
| `replay.py` | Replay model client, plus recorded search and page openers (no sockets) |
| `metrics.py` | `Rate`, guardrail confusion counts, extraction precision/recall |
| `datasets.py` | Loader, structure check, privacy scan |
| `datasets/*.v1.json` | The labelled synthetic cases, one file per agent |
