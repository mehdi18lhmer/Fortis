# Resolving the V16 migration collision

Usage keeps `V16__multiple_apps_per_subscription.sql`; Outlook becomes `V17__outlook_connection.sql`. Neither migration's SQL is changed. Outlook ADR numbering is now 0013.

Before deploying to each shared database, inspect its `flyway_schema_history` (version, description, script, checksum, success) and take a backup.

- Through V15: normal migration applies usage V16 then Outlook V17.
- Usage V16 already applied: normal validation and migration preserve that checksum and apply Outlook V17.
- Outlook previously applied as V16: stop automatic deployment. The database owner must reconcile that specific successful history entry to Outlook V17 only after checking its checksum and the actual schema against the unchanged SQL. Usage V16 remains pending and must then be applied with an explicit reviewed out-of-order migration, or another reviewed reconciliation procedure. Validate history and both schema changes afterward. A blanket `flyway repair` is insufficient: it could relabel the Outlook entry as usage while leaving the usage constraint unchanged.
- Failed or manually altered histories: investigate independently; do not delete history, baseline over it, or run destructive cleanup.

The workspace development database was inspected and had successful versions 1–15 only. No shared/production database was accessed or repaired. Automated PostgreSQL upgrade tests cover populated V13, V15 and usage-V16 histories; the complete backend suite also creates fresh databases.
