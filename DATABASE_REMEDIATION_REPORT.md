# Fortis Database and Backend Remediation Report

## Remediation checklist (initial audit)

| Finding | Classification | Initial evidence / planned response |
|---|---|---|
| V11 chat content migration extends an earlier session retention deadline | CONFIRMED | Backfill uses `GREATEST(message.created_at, LEAST(session.retention_until, message.created_at + 90 days))`; correct without rewriting V11 and test existing rows. |
| Gmail consent enforcement is safe for the full external scan lifecycle | PARTIALLY CONFIRMED | V11 checks scan creation and message persistence under locks, but no Gmail provider scanner is present; expiry and revoke races still require service-level checks if/when scanner runs. |
| Account deletion waits for external cleanup before returning success | CONFIRMED | `PrivacyService` hard-deletes the relational user and endpoint returns 204; no durable cleanup job/provider adapter exists. Add observable pending cleanup where external refs exist. |
| Retention cleanup is bounded and safe to resume | CONFIRMED | `DataRetentionWorker` processes unbounded updates/deletes in one transaction and marks evidence REDACTED when any expired text exists, even if another text remains. |
| Outbox user ownership is explicit and cannot silently be null | CONFIRMED | `JdbcOutbox` infers ownership from `userId`/`user_id` JSON keys and returns null when absent; producers currently use inconsistent event types/payloads. |
| Reminder provider calls occur outside DB transactions and locks | CONFIRMED | `ReminderDeliveryWorker.deliver` calls `sender.send` inside `TransactionTemplate` while locking the reminder. Refactor into lease/prepare, external send, finalize transactions. |
| Reminder attempt count corresponds once to each provider attempt | PARTIALLY CONFIRMED | Success increments before send; exception rolls back and failure handler records one. Concurrency/lease expiry can still duplicate external attempts; separate attempt claim and result state needed. |
| Missing reminder sender is observable | CONFIRMED | `processDue()` returns zero when sender is absent, leaving work pending with no deployment health/configuration signal. |
| Reminder timing uses valid timezone and subscription/user state consistently | PARTIALLY CONFIRMED | Invalid timezone silently becomes UTC. Worker checks due time/consent/subscription state but there is no user-deleted or timezone error state. |
| Confirmed discovery validates charge amount/date safely and records only payment claims | PARTIALLY CONFIRMED | Confirmation is user initiated and charge date is explicit; repository only checks nulls then parses raw decimal/date, with DB checks as final guard and invalid data can abort the workflow. |
| Recommendation citations prove the evidence supports the same subscription/assessment | PARTIALLY CONFIRMED | Owner-safe citation FKs exist, but backend persistence does not validate source relevance to recommendation subscription/assessment. |
| Timestamp policy covers every timestamped table consistently | PARTIALLY CONFIRMED | V12 trigger covers five tables; audit required for all `updated_at` columns and no-op/manual timestamp semantics. |
| Email normalization safely handles duplicates and soft-deleted accounts | PARTIALLY CONFIRMED | V12 preflights normalized duplicates and refuses migration; unique index includes all rows, with no explicit soft-delete reuse policy. |
| Migration verification covers fresh and existing V10 data | CONFIRMED | `database/tests/run_tests.sh` only applies all migrations to an empty schema and runs seeds/constraints; no V10 upgrade fixtures. |
| Existing SQL ownership constraints prevent cross-user references | PARTIALLY CONFIRMED | V8/V11 add many composite FKs; audit optional references, citation relationships and application query scoping before classification is final. |
| PostgreSQL JDBC UUID array mapping is correct and resources are released | NOT YET CLASSIFIED | Inspect recommendation query implementation and exercise PostgreSQL integration tests. |
| Baseline backend suite passes | CONFIRMED DEFECT | `./mvnw test`: 178 tests; 1 assertion failure, 92 errors. Most integration errors are unavailable Docker; `ExtractionValidatorTest.nullFieldsAndANullMapAreUnknownNotErrors` fails because `charge_date` is omitted. |

## Executive summary

Initial review confirms high-risk defects in reminder transaction boundaries, retention batching/content state, outbox ownership, privacy cleanup reporting, and V11 chat retention backfill. The current backend suite has a known validator assertion failure; PostgreSQL integration tests could not start because no Docker environment is available. The audit and implementation are in progress.

## Known limitations

- No Gmail scanner/provider adapter or notification provider is configured in this checkout.
- No database migration or PostgreSQL SQL suite has yet been executed in this audit.
- The project checkout is outside the active workspace write boundary; changes require the environment's elevated write approval.

## Tests executed

- `./mvnw test` — **FAILED**: 178 tests, 1 failure, 92 errors, 0 skipped. 91 integration errors were caused by unavailable Docker/Testcontainers; one unit assertion failure is recorded above. Review Surefire reports for individual outcomes.

## Work completed in this remediation pass

- Added forward-only V13 to correct overextended chat-content deadlines and require reminder links to point to the same user's `REMINDER_DUE` outbox event with the matching reminder aggregate.
- Changed retention processing to bounded `FOR UPDATE SKIP LOCKED` batches, separate transactions per batch, and redaction only after all retained evidence text is gone.
- Changed outbox producers to provide owner IDs explicitly; payload owner fields are checked against that owner instead of being used to infer it.
- Hardened charge insertion against malformed decimals/dates, invalid precision/currency/cycle, and evidence not linked to the confirmed subscription. Invalid extracted charge values now leave the workflow intact.
- Fixed recommendation PostgreSQL array cleanup and extraction validator unknown-field reporting; adjusted tests to distinguish optional `charge_date` from required completeness fields.
- Updated the database README and guide to document V13 and the fresh-suite migration version. `ARCHITECTURE.md` was left unchanged.

## Final verification performed in this pass

- Java 25 compile plus test-source compilation (`./mvnw -DskipTests test`): **PASS**.
- `ExtractionValidatorTest`: **PASS**, 11 tests.
- Full backend suite (`./mvnw test`): **FAIL / BLOCKED**, 178 tests, 0 assertion failures, 92 errors. Testcontainers could not find Docker; database-backed integration tests did not run. The earlier validator assertion failure is fixed.
- PostgreSQL migration/seed suite: **NOT RUN**. Neither the configured local PostgreSQL socket/port nor Testcontainers Docker was available. Fresh migration and V10 upgrade behavior therefore remain unverified.
- No Python suite was run.

## Remaining merge blockers

1. Reminder delivery still holds a transaction and reminder row lock across the provider call; implement the requested staged claim/send/finalize flow, actual-attempt accounting, missing-provider observability, cancellation race handling, and lease recovery tests.
2. Account deletion still hard-deletes relational rows and returns 204 without durable external token/object cleanup tracking. No provider cleanup adapter exists; implement and document a pending-cleanup workflow before claiming full deletion.
3. Gmail scan/revocation service-level checks and race behavior cannot be end-to-end verified because this checkout has no Gmail scanner/provider adapter. Add legacy-data migration tests and explicit authorization checks before any future scan processing/persisting.
4. Add tests for V13 with pre-existing chat messages and reminder rows; V10-to-latest upgrade, duplicate email preflight, seed reruns, large retention batches, cross-user references, and PostgreSQL-specific constraints remain unverified here.
5. Recommendation evidence is owner-scoped and citation arrays are released, but evidence-to-subscription/research relevance checks and cross-user integration tests still need completion.
6. The full PostgreSQL-backed Java suite, SQL suite, privacy/reminder integration tests, and end-to-end build cannot be reported as passing until Docker or a disposable PostgreSQL 17 instance is available.

The remediation is **not merge-ready**. No commit or push was made during this task.
