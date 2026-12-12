# Conversion for the competing V11–V13 history

This procedure is only for databases with the exact released history V1–V13 where V11 is `V11__privacy_and_provenance.sql`, V12 is `V12__delivery_charges_identity_and_retention.sql`, and V13 is `V13__preserve_chat_retention_deadlines.sql`. The historical SQL fixtures are retained in this directory for checksum verification. The converter also checks the current V1–V10 checksums and schema fingerprint. It rejects partial, modified, newer, and unknown histories. Do not run Flyway `repair`, delete history rows, or baseline around this procedure.

## Identify and back up

First inspect `public.flyway_schema_history` read-only and identify the exact script names, versions, checksums, success flags, and installed ranks. Do not infer compatibility from the version numbers alone. The safest check is the converter's preflight. For other histories, stop and request a reviewed migration plan.

Before converting, pause application writers and take a database-native backup to protected storage. Keep the file outside the repository and verify that the dump can be listed/restored. Example (substitute the actual connection settings using your approved secret store):

```sh
pg_dump --format=custom --file=/secure/backups/fortis-before-legacy-conversion.dump "$DATABASE_URL"
pg_restore --list /secure/backups/fortis-before-legacy-conversion.dump >/dev/null
```

Do not put credentials in shell history or commit dumps. Record the database name and backup location in the change ticket. Conversion requires PostgreSQL 17 or later and the `public` schema.

## Preflight and conversion

Run from the repository root with the backend runtime dependencies available. Set `FORTIS_DB_URL`, `FORTIS_DB_USER`, and `FORTIS_DB_PASSWORD` through the deployment secret manager. The exact database name must be independently checked and repeated in `--confirm-database`.

```sh
cd backend/core
./mvnw -DskipTests compile exec:java \
  -Dexec.mainClass=com.fortis.database.LegacyMigrationCompatibility \
  -Dexec.args="--action=preflight --confirm-database=fortis_database_name"
```

Proceed only when preflight reports the exact competing history and legacy schema. During a maintenance window, run:

```sh
./mvnw -DskipTests compile exec:java \
  -Dexec.mainClass=com.fortis.database.LegacyMigrationCompatibility \
  -Dexec.args="--action=convert --confirm-database=fortis_database_name"
```

The conversion is transactional. It preserves user records, reconciles the known inline chat-content, retention-default, usage-index, Gmail-provider consent, and outbox-owner differences, verifies the converted schema and relational data, and stores original V11–V13 rows in `public.fortis_migration_conversion_audit`. Flyway then validates and applies canonical V11–V18 and V22 with out-of-order enabled for this explicit operation only. No released migration file is edited.

If the conversion transaction commits but Flyway cannot finish, correct the deployment issue and use `--action=resume` with the same confirmed database. Resume verifies the audit and converted schema before applying Flyway. Do not rerun `convert`. A subsequent `convert` is explicitly rejected.

## Expected verification

Successful completion prints that Flyway validated and applied the canonical chain through V22. Verify all 22 successful versions, `fortis_migration_conversion_audit` containing the original rows, and the expected foreign keys, indexes, constraints and triggers. Run application health checks and representative reads before reopening traffic. Review `DATABASE_FINAL_VALIDATION_REPORT.md` and `database/tests/` for the verification suite.

The conversion does not delete user rows or shorten explicitly stored session retention deadlines. It restores bounded inline chat compatibility while preserving the separate retained content row, and changes only the session retention *default* for future rows. It refuses duplicate event IDs that would violate canonical uniqueness and ambiguous ownership/consent/content relationships.

## Recovery and manual intervention

Any preflight or transactional conversion failure leaves the database unchanged. If the conversion committed and later Flyway migration fails, keep writers paused and use `resume` after resolving the reported deployment issue. If verification or resume reports a schema mismatch, stop and restore the verified pre-conversion backup under the incident recovery process, or request a separately reviewed repair plan. Never manually edit Flyway rows or drop application tables. Partial histories and any conflicting rows require explicit owner review and a bespoke, data-preserving plan.

The automated compatibility tests use disposable PostgreSQL 17 databases only. Never point them at a shared, staging, or production database.
