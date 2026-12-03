# Step B — value assessment + first recommendation (ARCHITECTURE.md §9, §10, §18 step 8)

```
PUT /v1/subscriptions/{id}/questionnaire ──► questionnaire_responses + outbox ANALYSIS_REQUESTED (one transaction)
                                                   │
                       AnalysisWorker ─► AnalysisService (Step A, extended)
                                           │ Python /v1/analysis/run    (costs, reminders)
                                           │ Python /v1/value/assess    (YOUR draft policy: assess_value())
                                           ▼
                              ONE transaction: … + value_assessments + template recommendation
```

## What was added

| Where | What |
|---|---|
| `ai/service/fortis_ai/api/value_wire.py` + `app.py` | `POST /v1/value/assess`: raw price + answers in → Python runs the Financial Analyzer itself, then your `assess_value()` unchanged. Notes are refused by the contract. |
| `questionnaire/*` | `GET/PUT /v1/subscriptions/{id}/questionnaire`. Every save is a new row (history is kept). Saving asks for a new analysis. Another user's subscription gives 404. |
| `analysis/ValueClient`, `ValueAssessmentRepository` | The call to Python and the `value_assessments` rows, linked to the analysis run and the exact questionnaire row used. |
| `recommendations/*` | `RecommendationTemplates` (no LLM) and `RecommendationService`. A newer suggestion expires the older open one. |

## The DRAFT gate (important)

Your policy says `value-v1-draft` / `DRAFT`: **"not approved for user-facing labels"** (§9.4). So:
- assessments are stored (internal, reproducible);
- recommendations are stored with **`status = DRAFT`**, which the app must not show;
- when the team approves the rubric and the policy returns `policy_status = "APPROVED"` **and** the version is added to `fortis.value.approved-policy-versions` (Step C), new recommendations become `PRESENTED`. No Java change is needed.

The template only uses `KEEP` and `REVIEW`. **LOW never becomes a cancellation** (§9.2, §19.10), and no alternative or cheaper plan is ever named (§19.11).

## Your 2 new TODOs

| # | Method | Test |
|---|---|---|
| B1 | `recommendations/RecommendationTemplates.draft()`: level → action + explanation | `./mvnw test -Dtest=RecommendationTemplatesTest` |
| B2 | `questionnaire/QuestionnaireService.save()`: ownership, then save, then ask for an analysis | `./mvnw test -Dtest=QuestionnaireIntegrationTest` |

With all 8 TODOs done (4 from steps 1–4, 2 from Step A, 2 here), `./mvnw test` shows **135 tests, 0 failures**. Next: `STEP_C.md` (2 more TODOs, 153 tests in total).

## Limits

- **No usage data yet**, so every label is `usage_missing` / provisional. The policy can never say `LOW` without verified zero usage, so `LOW` cannot happen yet (by design).
- **This step depends on your Value Policy files** (`ai/service/fortis_ai/policies/value.py`, `schemas/value.py`), which were uncommitted when this was written.
- `GET /v1/recommendations` and the subscription endpoints are step C.
