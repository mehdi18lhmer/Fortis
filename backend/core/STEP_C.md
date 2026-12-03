# Step C — read endpoints (ARCHITECTURE.md §11.1, §18 step 9)

| Endpoint | Returns |
|---|---|
| `GET /v1/subscriptions` | The user's cards, soonest renewal first: merchant, plan, price (original currency + cycle), monthly equivalent, renewal date and its basis, state, evidence count, next reminder, usage coverage |
| `GET /v1/subscriptions/{id}` | One card |
| `GET /v1/subscriptions/{id}/evidence` | Evidence provenance and the **quotes** that support each field. Never the raw receipt text |
| `GET /v1/subscriptions/{id}/value-assessment` | Newest assessment. The **label is withheld** unless its policy version is approved |
| `GET /v1/recommendations` | Only `PRESENTED` suggestions (drafts, expired and answered ones are hidden) |

Every endpoint is owner-scoped in its SQL. Another user's id gives **404**, and no login gives **401**.
Unknown values are `null`, never `0`: an unknown price is `null`, and no usage device gives `usageCoverage: NONE_CONNECTED`, not "0 hours".
There is deliberately **no** `POST /v1/subscriptions`: subscriptions only come from confirmed evidence (§11.1).

## Policy approval: one switch

`fortis.value.approved-policy-versions` in `application.properties` (read by `analysis/PolicyApprovals`) is **empty**: the team has approved nothing yet. Because of that:
- `/value-assessment` answers `level: null, withheldReason: POLICY_NOT_APPROVED`;
- recommendations stay `DRAFT`, so `GET /v1/recommendations` is `[]`.

When the team approves a rubric: Python reports `policy_status = APPROVED` for that version, and the version is added to this property in a reviewed PR. From then on, labels show and new recommendations are `PRESENTED`.

## Your 2 new TODOs

| # | Method | Test |
|---|---|---|
| C1 | `analysis/ValueAssessmentView.from()`: the draft gate (hide level **and** reasons unless approved) | `./mvnw test -Dtest=ValueAssessmentViewTest` |
| C2 | `recommendations/RecommendationQueryRepository.findPresented()`: one SQL query with JOINs | `./mvnw test -Dtest=RecommendationReadIntegrationTest` |

With all 10 TODOs done, `./mvnw test` shows **153 tests, 0 failures**.

## Limits
- `usageCoverage` is only `NONE_CONNECTED` or `UNKNOWN` until usage tracking exists.
- No paging yet. Fine for a few dozen subscriptions per user.
- Next: **D**, the Expo subscription card (§18 step 10), which reads `GET /v1/subscriptions`.
