# Fortis Database Final Validation Report

**Scope:** database migrations V1–V13, PostgreSQL seeds and SQL tests, backend outbox ownership contract, account deletion entry point, and alignment with `ARCHITECTURE.md`.

## Executive summary

The V1–V13 schema is internally coherent for a fresh database and follows Fortis’s main boundaries: PostgreSQL is the canonical store, tenant data is owner-scoped, chat content is retained separately from message metadata, reminder events are linked to their own owner, and the schema does not add banking, payment execution, or browser-monitoring features.

The complete fresh PostgreSQL migration/seed/integrity suite passed, including new V13 chat-retention and reminder-ownership regressions. The V1–V10-to-V11–V13 legacy-chat upgrade scenario also passed. This validates this branch’s migration chain on PostgreSQL; it does **not** resolve the documented replacement-baseline limit or make this PR merge-ready against the current `main` migration history.

**Recommendation: not ready for integration yet.** Before integration, choose and document one canonical Flyway migration lineage with the base branch. The current branch uses V11–V13 for privacy/provenance, delivery/identity/retention, and V13 corrections; current `origin/main` uses those same version numbers for Gmail connection, research lookup, and workflow-run migrations. Merging both histories as-is creates duplicate Flyway versions. There is also a confirmed charge-evidence integrity gap and a legacy outbox owner backfill gap that need a forward migration after the canonical version sequence is agreed.

## Architecture compliance

- **Compliant in schema:** user data has explicit owners; private evidence and chat text are separated into bounded-retention tables; unknown usage can remain `NULL`; recommendation citations distinguish private evidence from public research; value assessments are persisted separately from LLM outputs; the schema has no bank/payment execution or browser history model.
- **Compliant with a backend dependency:** PostgreSQL itself does not enforce tenant authorization on every query. The database README correctly leaves authenticated, user-scoped reads/writes to Spring Boot. The Python service must continue to receive authorized inputs from Spring Boot and must not connect to PostgreSQL.
- **Evidence limitation:** a receipt or invoice is evidence for a user claim. The schema cannot establish bank settlement, and the architecture explicitly does not include banking integrations. Charge records must therefore not be presented as bank-verified payments.
- **Partial implementation:** account deletion cascades relational data, but external token and protected-object cleanup is not implemented or tracked to completion (details below).

## Table and relationship coverage

The PostgreSQL V1–V13 schema contains exactly **33 tables**. Four are global/reference tables or the account root; 29 tables carry `user_id`. Of those 29, 27 require a non-null `user_id`; `agent_runs.user_id` is nullable for public/system runs, and `outbox_events.user_id` is nullable for unowned system events. These nullable cases are intentional only when the event/run is genuinely global; known user-owned outbox event types now require an explicit owner in the Java repository.

| Domain | Tables | Relationship coverage reviewed |
|---|---|---|
| Identity and authorization | `users`, `devices`, `consents`, `connections` | Devices, grants, and connections reference their user. Gmail scan authorization and consent-revocation behavior are guarded by V11 constraints/triggers and SQL regression coverage. |
| Subscriptions and provenance | `merchants`, `subscriptions`, `evidence`, `evidence_texts`, `subscription_charges` | Subscriptions are user-owned and reference shared merchants; evidence references same-user subscriptions/connections; retained evidence text is owner-linked. Charge rows enforce same-user subscription/evidence when present, but evidence is optional and is not constrained to the referenced subscription. |
| Usage | `usage_daily`, `service_identity_map` | Usage is scoped to its owner/device and supports `NULL` (unknown) separately from measured zero. Identity mappings are owner/subscription scoped. |
| Analysis | `user_preferences`, `questionnaire_responses`, `analysis_runs`, `analysis_results`, `value_assessments` | Owner-scoped inputs, runs, results, and assessments use owner-aware references; cross-user assessment/run/subscription cases are covered by SQL tests. |
| Recommendations and research | `recommendations`, `recommendation_feedback`, `service_catalog`, `research_findings`, `recommendation_sources` | Recommendations and feedback are owner-scoped; sources resolve to either same-user evidence or a global research finding. Relevance to a particular subscription still depends on deterministic backend validators. |
| Workflow and notification | `notifications`, `action_approvals`, `agent_runs`, `outbox_events`, `reminders` | User-owned rows have owner references; public research runs/events may be unowned. V13 enforces reminder-to-outbox owner linkage and validates reminder aggregate/type. Approvals and private run inputs are owner-scoped. |
| Email discovery | `email_scan_runs`, `email_message_refs`, `discovery_candidates` | Scan/message references carry user and connection ownership; candidates reference same-user evidence/message/subscription and producing runs. Consent revocation cancels running scans. |
| Chat | `chat_sessions`, `chat_messages`, `chat_message_contents`, `chat_message_sources` | Sessions/messages/content/citations are owner-linked. Message content must resolve while retained; deletion requires clearing the message pointer and leaves a purge timestamp. Citations are owner-scoped. |

The checks establish table existence and cover a useful set of high-risk relationships, but they do not attempt a negative test for every foreign key and every optional link in all 33 tables. The database is not a row-level-security boundary; authenticated repository scoping remains required.

## Confirmed database defects and remediation

1. **V11 chat retention backfill could extend an expired session deadline.** Its `GREATEST(message.created_at, ...)` calculation could set content expiry later than the session deadline when that deadline predated message creation. V13 now clears the reference, stamps the message as purged, and deletes the already-expired content; otherwise it clamps content retention to the earlier session deadline. The V13 regression and legacy upgrade test both passed on PostgreSQL.
2. **Reminder/outbox links lacked owner integrity before V13.** A single-column FK could let a reminder point to another user’s event. V13 adds a unique `(user_id,id)` key and a composite owner FK, plus a trigger requiring the matching reminder aggregate and `REMINDER_DUE` type. New SQL tests passed for wrong-owner rejection, wrong-aggregate rejection, valid linking, and pointer clearing.
3. **Known user-owned outbox events could be constructed without an explicit owner.** All current production producers supply `userId`, but `OutboxEvent.New` and `JdbcOutbox` previously allowed a null owner for `EVIDENCE_RECEIVED`, `ANALYSIS_REQUESTED`, and `REMINDER_DUE`. The repository now rejects those ownerless event types. A backend integration regression was added; its execution status is listed below.
4. **V11 legacy outbox migration only recognizes camel-case `payload.userId`.** The database guide documents snake-case `user_id`, and V11’s backfill ignores that alias. Historical user events containing only `user_id` can therefore remain `outbox_events.user_id = NULL`, and account deletion will not cascade those rows. Current Java producers use camel-case payloads and explicit owner fields, but the migration mismatch is real for legacy rows. Do not rewrite V11; add a reviewed forward correction after the canonical migration sequence is agreed.
5. **Subscription charges can be inserted without evidence.** `subscription_charges.evidence_id` is nullable. Its FK checks same-user ownership only when present and does not ensure evidence is linked to the charge’s subscription or represents a payment claim. The backend receipt flow performs stronger validation, but direct SQL and other writers can bypass it. A forward constraint should require suitable same-user evidence and associate it to the same subscription where the product contract permits. Do not claim bank settlement; no settlement integration exists.

## Missing constraints

- A database-level non-null/appropriate-evidence rule for `subscription_charges`, plus a same-user, same-subscription relation to the supporting evidence. Existing application validation is not equivalent to a database guarantee.
- A safe forward backfill for V11 historical outbox rows using the documented `user_id` payload alias, with conflict/missing-owner preflight rather than silently assigning or discarding ownership.
- The schema does not enforce tenant authorization at query time with RLS. This is an intentional backend responsibility documented in `database/README.md`; repositories must always scope operations to the authenticated principal.

V13’s reminder-owner constraint is present and passed behavioral tests. The named FK is accompanied by a trigger that checks event type and aggregate; the FK alone cannot encode those two additional predicates.

## Chat content deletion and retention

V11 separates private content into `chat_message_contents`, limits content to 8,000 characters, and requires `retention_until >= created_at`. A deferred trigger requires `chat_messages.content_ref` to resolve while retained; deleting content while the reference remains is rejected. The application retention path clears the pointer and records `content_purged_at` before deleting content. V13 fixes the earlier-session-deadline backfill case without extending a deadline. The new SQL regression verified both rejected premature deletion and valid pointer-clear/purge behavior. The legacy upgrade test verified immediate purge when a session deadline predates the message and preservation of a valid shorter session deadline.

## Account deletion and external cleanup

The authenticated deletion endpoints call a hard delete of the `users` row; database cascades remove owned relational rows, including user-owned outbox events. SQL coverage confirms relational deletion preserves other users and shared research. Repeated deletion retains the existing endpoint behavior.

The implementation does not perform or track external cleanup. In particular, there is no provider adapter for remote Gmail/OAuth token revocation and no protected-object storage deletion adapter or durable retry state for these operations. The database only stores a token reference; deleting that reference does not revoke the provider token. Until adapters and observable cleanup status are implemented, the endpoint’s relational deletion must not be described as complete removal from those external systems.

## Test coverage and missing tests

Existing SQL coverage exercises ownership, approvals, source/scan consent, traceability, duplicate constraints, unknown-versus-zero usage, seed reruns, account cascades, email normalization, timestamps, and selected deletion rules. The seed rerun test checks that all 33 tables exist and that repeated seed loading preserves contents; it is not a complete integrity test for every table.

Added regressions:

- `database/tests/v13_regression_test.sql`: reminder owner/aggregate constraints and chat content retention/deletion.
- `database/tests/v13_upgrade_test.sh`: existing chat rows present at V11 migration time, followed through V13.
- `OutboxRetentionIntegrationTest`: explicit outbox owner despite payload alias absence, conflicting aliases, and rejection of ownerless known user events.

Still missing or incomplete:

- Negative ownership tests for every owner-bearing FK and every optional reference across all 33 tables.
- SQL migration test for the V11 snake-case outbox-owner backfill gap and conflict handling.
- Database test requiring evidence for each charge and requiring charge/evidence subscription association.
- Gmail consent-revocation races under concurrent transactions and real external scan processing; SQL tests cover constraint behavior, not an external Gmail operation.
- Backend tests for remote token revocation and protected-object cleanup retries; adapters/tracking do not exist.
- Broad reminder/provider failure, cancellation-race, and worker lease integration coverage against PostgreSQL remains a backend concern; database SQL tests do not establish those worker guarantees.
- Recommendation-source relevance to the exact subscription remains a validator/backend test responsibility beyond the owner/source FK checks.

## Migration compatibility limitations

- V1–V7 are a replacement baseline and intentionally require a fresh database. The README documents this; `run_tests.sh` refuses to run against a nonempty public schema. No conversion from the earlier MLP baseline is supplied.
- Fresh V1–V13 application succeeded on PostgreSQL. A V1–V10 schema with pre-existing chat rows successfully applied V11–V13 in the dedicated upgrade test.
- The V10 scenario tested here is specifically the legacy chat-content upgrade path; it does not simulate every possible production history/data anomaly or a fully populated V10 database.
- The branch’s V11–V13 migration names conflict with the migrations now on `origin/main`: upstream V11 is `gmail_connection`, V12 is `research_lookups`, and V13 is `workflow_runs`; this branch uses different V11–V13 contents. Flyway cannot safely combine the histories unchanged. The PR currently reports a dirty/conflicted merge state. Do not resolve this by silently renaming or rewriting already-applied migrations; the integration team must select a canonical lineage and prepare a reviewed forward/bridging plan.
- No migration rollback scripts are provided. Recovery relies on backups and forward corrections; test migrations on a disposable PostgreSQL clone before production rollout.

## Remaining backend dependencies

- Spring Boot must continue enforcing authenticated tenant scoping because there is no RLS.
- External Gmail/OAuth token revocation and external protected-object deletion require adapters and durable retry/observability before deletion can claim full external cleanup.
- Notification delivery requires an approved provider adapter; the database records delivery state but cannot provide delivery itself.
- Charge validation and recommendation evidence relevance require deterministic backend checks in addition to database integrity.
- Python remains a private compute service and must not access PostgreSQL directly.

## Verification results

Executed against PostgreSQL 18.6 on the local disposable test server (the documented target is PostgreSQL 17):

- Fresh V1–V13 migrations: **PASS** (`fortis_final_validation`).
- Seed loading twice and all existing SQL integrity/traceability tests: **PASS**.
- New V13 chat-retention and reminder-ownership SQL regressions: **PASS**.
- V1–V10 with existing chat records, then V11–V13 upgrade: **PASS** (`fortis_v13_upgrade_validation`).
- Shell syntax checks for `run_tests.sh` and `v13_upgrade_test.sh`: **PASS**.
- `git diff --check`: **PASS** after the report and code changes.
- Backend Java OutboxRetentionIntegrationTest: **PASS**, 4 tests, 0 failures/errors, using a fresh database; Flyway validated and applied all 13 migrations.
- Full backend suite: **not run in this validation phase**.
- Old MLP replacement-baseline migration: **not tested**, because this branch explicitly does not provide that conversion.

## Final recommendation

**Not ready for integration/merge until the migration lineage is reconciled with current `main`.** Within this branch’s V1–V13 replacement baseline, fresh migrations, seed reruns, V13 chat retention, V13 reminder ownership, and the tested V10 upgrade path pass on PostgreSQL. Before the PR can be integrated, resolve the conflicting migration histories, then add forward corrections for the V11 outbox owner alias and mandatory charge evidence/association. External deletion dependencies also need implementation or an explicit supported pending-cleanup workflow before the product can claim complete account erasure.
