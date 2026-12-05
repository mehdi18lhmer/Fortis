# ADR 0008 — The workflow orchestrator: one definition of every workflow, a run record, workers report into it

**Status:** Proposed (built on 2026-12-04; awaiting the project owner's review).

**Date:** 2026-12-04

## Context

- ARCHITECTURE.md §3.6: the orchestrator is a Spring Boot **workflow**, not an autonomous multi-agent conversation. It orders operations, drives retries, waits at approval gates, persists results and keeps an audit trail.
- Before this ADR there was no single orchestrator. Five outbox workers (Discovery, Gmail scan, Analysis + value, Research, reminders) each claimed their own event type, and each producer queued the next job itself. The order of steps lived only in scattered `outbox.add(...)` calls. Nothing recorded one receipt's path from "uploaded" to "analysed", or where it stopped.
- The outbox already gives at-least-once delivery, idempotency keys, leases and retries with backoff (V6/V8). Existing tests pin the outbox keys and payloads.

## Decision

1. **One place defines every workflow.** `com.fortis.orchestration.Workflow` is an ordered list of steps per workflow, version `workflows-v1`:

   | Workflow | Steps | Started by (trigger) |
   |---|---|---|
   | `RECEIPT` | `DISCOVERY` (job `EVIDENCE_RECEIVED`) → `USER_REVIEW` (user gate) → `ANALYSIS` (job `ANALYSIS_REQUESTED`) | receipt upload (`UPLOAD`), each new Gmail message (`GMAIL`) |
   | `ANALYSIS` | `ANALYSIS` | daily scheduler (`DAILY`), questionnaire saved (`QUESTIONNAIRE`) |
   | `PRICE_CHECK` | `RESEARCH_LOOKUP` (job `RESEARCH_LOOKUP_REQUESTED`) | the user asks for an official price (`USER`) |
   | `GMAIL_SCAN` | `GMAIL_SCAN` (job `GMAIL_SCAN_REQUESTED`) | Gmail connected (`INITIAL`), "Check now" (`MANUAL`) |

   A JOB step's outbox event type is fixed in the definition: the orchestrator refuses to start a step with the wrong kind of job.

2. **V1 rule: no automatic chain of two jobs.** A job step is either first or right after a user gate. So every hand-off happens in a business transaction that already exists: opening the workflow (receipt saved), or the user's answer (discovery confirmed). The run record, the step change and the next job's outbox event commit together with that change, or not at all. No hand-off can be lost between two workers. Automatic chaining (e.g. analysis → recommendation agent) will need a job factory in the orchestrator and a new definition version.

3. **The run record.** `workflow_runs` (V13): workflow, definition version, subject (evidence / user / lookup / connection id), trigger, status `RUNNING` / `WAITING_FOR_USER` / `COMPLETED` / `FAILED`, current step, outcome code, times. `workflow_steps`: every step is created when the run starts (the whole plan is visible), with status `PENDING` / `RUNNING` / `RETRYING` / `WAITING` / `SUCCEEDED` / `FAILED` / `SKIPPED`, attempts, error code and outcome. Only ids and safe codes (`[A-Z0-9_]`) are stored, never receipt text or AI output.

4. **Workers stay, and report.** A step's `job_key` is its outbox event's idempotency key (unique), so a worker's report finds its step without any change to event payloads. Workers call `JobReports`: `started`, `succeeded` (go on), `endedWorkflow` (stop early, e.g. `NOT_A_SUBSCRIPTION`), and `retrying` or `failed` after `failWithBackoff`. Reports **never throw**: they are bookkeeping, written after the real work committed. A missed report cannot block the user: closing a gate marks earlier unfinished steps done. Each change locks the run row (`FOR UPDATE`); late or duplicate reports for a finished step are ignored.

5. **User gates.** `Workflows.continueAfterUser(RECEIPT, user, evidence, decision, nextJob)` runs in the confirm/reject transaction. Confirm closes `USER_REVIEW` (`CONFIRMED` / `CORRECTED`) and queues `ANALYSIS` with the same key as before (`analysis:candidate-confirmed:<candidate>`). Reject ends the run `REJECTED`. Receipts from before V13 have no run: their job is queued as before.

6. **API and retention.** `GET /v1/workflows?limit=` (≤ 50) and `GET /v1/workflows/{id}` show the user's own runs with their steps (404 for another user's). Finished runs are deleted after 30 days (`fortis.workflows.retention`, a §20 default like chat); runs waiting for the user are kept. Runs are deleted with their user (`ON DELETE CASCADE`).

## Consequences

- The question "where is my receipt?" now has an answer: a run with its current step, attempts and last error code.
- `REMINDER_DUE` is not a workflow yet: its delivery worker does not exist. It becomes one when the notifications module is built.
- The daily analysis opens one `ANALYSIS` run per user per day, kept 30 days.
- The privacy export does not include workflow runs yet. They are operational metadata (ids and codes), but this should be decided with the export format.
- Slice tests that build a service without PostgreSQL use `Workflows.untracked(outbox)`: same jobs, no record.
