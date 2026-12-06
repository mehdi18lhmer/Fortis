# Database and privacy remediation report

## Scope

This change addresses the database and backend gaps identified against `ARCHITECTURE.md`, especially consent enforcement for email discovery, retention of stored content, account deletion, citation integrity, and traceable AI/tool output. The changes are additive in migration `V11__privacy_and_provenance.sql`; earlier migrations were not rewritten.

## Modifications

- **Email discovery consent:** Gmail connections now bind to an owned `EMAIL_RECEIPT` / `DISCOVERY` consent. The migration rejects active Gmail connections that cannot be bound safely. Database triggers block activating an unauthorized connection, starting scans without the matching active consent, and attaching Gmail messages outside an authorized running scan. Consent or connection revocation disables the connection and cancels running scans.
- **Retention enforcement:** `chat_sessions` and `evidence_texts` now have required 90-day retention deadlines by default, including deadlines backfilled for existing records. Chat message text moves from `chat_messages` into owner-scoped `chat_message_contents`, with per-item expiry and reference checks. `DataRetentionWorker` redacts expired receipt evidence and deletes expired receipt/chat content and sessions.
- **Account deletion:** Added authenticated `POST /v1/privacy/delete-request`. The service deletes the authenticated user record; existing ownership foreign keys cascade deletion through account data, and outbox events now carry an optional owner foreign key so user-owned events cascade too. Historical outbox entries whose owner was already deleted are retained as processed with `OWNER_DELETED` status.
- **Evidence provenance:** Added normalized `recommendation_sources` and `chat_message_sources` tables with owner-safe foreign keys and exactly-one-source constraints. Resolvable recommendation citations are backfilled. New recommendation writes persist source rows, and recommendation responses expose evidence and research finding IDs.
- **Usage deduplication:** Usage event uniqueness now includes the device/source identity, allowing the same event identifier on separate devices while still preventing a duplicate on one device.
- **AI/tool traceability:** Added object-valued `tool_versions_json` columns to agent runs and chat messages.
- **Documentation and fixtures:** Updated `ARCHITECTURE.md`, `DATABASE_GUIDE.md`, and `database/README.md` for the schema behavior, migration count, and ownership/retention rules. Updated synthetic seed data and SQL constraint-test fixtures for the new schema shape.

## Files changed

- `database/migrations/V11__privacy_and_provenance.sql`
- `backend/core/src/main/java/com/fortis/privacy/DataRetentionWorker.java`
- `backend/core/src/main/java/com/fortis/privacy/PrivacyController.java`
- `backend/core/src/main/java/com/fortis/privacy/PrivacyService.java`
- `backend/core/src/main/java/com/fortis/common/outbox/JdbcOutbox.java`
- `backend/core/src/main/java/com/fortis/recommendations/RecommendationRepository.java`
- `backend/core/src/main/java/com/fortis/recommendations/RecommendationQueryRepository.java`
- `backend/core/src/main/java/com/fortis/recommendations/RecommendationView.java`
- `backend/core/src/main/java/com/fortis/users/UserRepository.java`
- `backend/core/src/main/resources/application.properties`
- `database/seeds/test_data.sql`
- `database/tests/constraints_test.sql`
- `ARCHITECTURE.md`, `DATABASE_GUIDE.md`, and `database/README.md`

## Verification and limits

No database migration or test suite was run during this work. The migration still needs to be applied to a disposable PostgreSQL database and the SQL/backend suites run before deployment. `git diff --check` and source-level consistency checks are the only verification performed for this report.

This closes the persistence and enforcement gaps for the current relational flows. Gmail OAuth/scanning integration and chat generation are not implemented by these changes; the database now enforces consent if a Gmail scanning path is added, and the citation/content tables are ready for chat writes. External token or object-storage cleanup is not implemented because those integrations are not present in the current code path. Unresolvable legacy recommendation IDs remain in the legacy JSON field for reconciliation; only references that point to existing rows can be backfilled into normalized citation records.
