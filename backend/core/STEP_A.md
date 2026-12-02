# Step A — analysis + renewal reminders (ARCHITECTURE.md §18 steps 6–7)

```
confirm (step 4) ──► outbox: ANALYSIS_REQUESTED ◄── DailyAnalysisScheduler (05:00 UTC, once per user per day)
                              │
                AnalysisWorker┘──► AnalysisService
                                     │ read: user's subscriptions + reminder history (only this user)
                                     │ AnalysisRequestBuilder ──► Python POST /v1/analysis/run   (no transaction)
                                     │        Financial Analyzer: monthly/annual equivalents
                                     │        Monitoring Engine: which reminder is due TODAY
                                     ▼
                         ONE transaction: analysis_runs + analysis_results
                                          + reminders (QUEUED) + outbox REMINDER_DUE   ← ReminderService
                                          + cancel queued reminders that are no longer right
```

## What was added

| Where | What |
|---|---|
| `database/migrations/V9__renewal_date_basis.sql` | `subscriptions.next_renewal_basis`: `STATED_ON_EVIDENCE` (from the receipt), `USER_PROVIDED` (typed by the user), `ESTIMATED`. NULL = not recorded, so no reminder. |
| `ai/service/fortis_ai/api/analysis_wire.py` + `app.py` | `POST /v1/analysis/run`: JSON in → the existing `run_analysis()` → JSON out. Money as decimal strings, null = unknown. No LLM. |
| `common/ai/AiServiceHttp` | One shared HTTP helper (token header, timeouts, safe error codes) for discovery and analysis. |
| `analysis/*` | Request/response records, `HttpAnalysisClient`, `AnalysisRequestBuilder`, `AnalysisService`, `AnalysisWorker`, `DailyAnalysisScheduler`. |
| `reminders/*` | `ReminderSettings` (lead days 7 and 1 before a renewal, temporary default), `ReminderRepository`, `ReminderService`. |
| `discovery/DiscoveryReviewService` | Confirm now records the date's basis and asks for an analysis (same transaction). |

Config renamed: `fortis.discovery.worker.enabled` → `fortis.workers.enabled` (it now covers every worker).

## Your 2 new TODOs

| # | Method | Test |
|---|---|---|
| A1 | `analysis/AnalysisRequestBuilder.schedule()` — only send a renewal date we can prove | `./mvnw test -Dtest=AnalysisRequestBuilderTest` |
| A2 | `reminders/ReminderService.queueDue()` — reminder + outbox event in one transaction | `./mvnw test -Dtest=ReminderServiceIntegrationTest` |

Do them **after** TODOs 1–4 from `STEPS_1-4.md`. The next step continues in `STEP_B.md` (2 more TODOs; with all 8 done: **135 tests, 0 failures**).

## Decisions and known limits

- **Reminders are only for dates we can back up.** A date from the receipt or the user is used. A date whose source was never recorded (rows from before V9) is not, and estimated dates are switched off.
- **Lead days 7 and 1, at 09:00 in the user's time zone**, for everyone (temporary §20 default). Per-user choice comes later.
- **Nothing delivers reminders yet.** `REMINDER_DUE` events wait in the outbox for the future notifications worker. That worker must skip reminders whose state is `CANCELLED`.
- **Cycles the analyzer can't compute** (`SEMIANNUAL`, `BIENNIAL`, `IRREGULAR`) are sent as `UNKNOWN`: no monthly cost is invented.
- **A reminder that was cancelled cannot come back** with the same (subscription, date, lead days), because the database's unique identity blocks it. This is rare (a date changed and then changed back).
- **The daily job queues every user with an upcoming renewal at 05:00 UTC.** That's fine for an MVP, but it should be batched when there are many users.
