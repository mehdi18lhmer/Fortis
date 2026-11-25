# Fortis PostgreSQL database

This directory contains the PostgreSQL system of record described by the root [`ARCHITECTURE.md`](../ARCHITECTURE.md), §§6, 7, 9, 13 and 19. It contains no banking, payment, or browser activity schema. PostgreSQL owns canonical subscription, consent, provenance, usage, feature, recommendation, and workflow records. Spring Boot is expected to enforce authenticated user access and transaction boundaries; the database additionally rejects cross-user references between owned records.

For a student-friendly overview of the 19 tables and how data moves through them, see [`DATABASE_GUIDE.md`](../DATABASE_GUIDE.md).

The SQL targets PostgreSQL 18 and uses built-in `gen_random_uuid()`. Monetary values use `NUMERIC`; currencies are stored as uppercase three-letter codes and original amount, currency, and billing cycle are retained. Timestamps are `TIMESTAMPTZ`, renewal days are `DATE`, and usage is nullable: `NULL` means unknown/unobserved while `0` means a measured zero. The currency check validates the ISO 4217 code shape, not membership in the maintained ISO registry.

## Migrations

Files follow Flyway's versioned SQL naming convention. Apply once, in version order, with a migration tool such as Flyway (recommended for application environments):

```sh
flyway -url='jdbc:postgresql://localhost:5432/fortis' \
  -user='fortis' -password="$FORTIS_DB_PASSWORD" \
  -locations='filesystem:database/migrations' migrate
```

The same SQL can be applied directly with `psql` to an empty database. `ON_ERROR_STOP` ensures a failing migration halts the sequence:

```sh
export PGHOST=localhost PGPORT=5432 PGDATABASE=fortis PGUSER=fortis
psql -v ON_ERROR_STOP=1 -f database/migrations/V1__core_tables.sql
psql -v ON_ERROR_STOP=1 -f database/migrations/V2__usage_tables.sql
psql -v ON_ERROR_STOP=1 -f database/migrations/V3__ml_tables.sql
psql -v ON_ERROR_STOP=1 -f database/migrations/V4__recommendation_tables.sql
psql -v ON_ERROR_STOP=1 -f database/migrations/V5__catalog_and_notifications.sql
psql -v ON_ERROR_STOP=1 -f database/migrations/V6__audit_and_outbox.sql
```

Install PostgreSQL 18 using the official packages for your operating system or the official PostgreSQL container image. Create a role and database (run as a PostgreSQL administrator):

```sql
CREATE ROLE fortis LOGIN PASSWORD 'replace-with-a-secret';
CREATE DATABASE fortis OWNER fortis;
```

Supply the password through a local secret mechanism (for example `PGPASSFILE` or a secret manager), never commit it. Do not use the illustrative password above in a deployed environment. Migration files are intentionally ordered as follows:

1. `V1`: users, devices, consents, connections, merchants, subscriptions, evidence.
2. `V2`: device-owned daily usage.
3. `V3`: preferences, feature snapshots, classifications.
4. `V4`: recommendations and feedback.
5. `V5`: service catalog, prices, notifications.
6. `V6`: approvals, agent audit runs, transactional outbox.

Do not rerun a migration against an already migrated database. Flyway records applied versions and checksums. For a disposable database being managed only with `psql`, drop and recreate that database before replaying all six files.

## Table guide

| Table | Purpose and ownership |
|---|---|
| `users` | Account identity reference, locale, timezone, default currency, lifecycle timestamps. At least one of email or identity reference is required. |
| `devices` | User-owned client/device public identity and revocation/last-seen timestamps. No private device secret is stored. |
| `consents` | Per-user source and purpose grant, scoped JSON, policy version, grant/revocation times. |
| `connections` | User-owned source/provider link and sync status. `encrypted_token_ref` is only an external protected-secret reference; tokens themselves do not belong here. |
| `merchants` | Shared canonical merchant names, aliases, app package identifiers, and category. |
| `subscriptions` | User's merchant-plan claim, original monetary amount/currency/cycle, renewal date, lifecycle state, and confidence. |
| `evidence` | Protected evidence pointer, source/event provenance, extraction metadata, optional subscription and connection links, dedupe hash, and retention deadline. Raw documents/private email bodies are not stored. |
| `usage_daily` | Per-user, per-device, per-merchant day aggregate with coverage and quality. Nullable seconds preserve unknown versus measured zero. |
| `user_preferences` | One versioned set of explicitly declared interests and optional user-provided context per user. |
| `subscription_features` | Immutable feature-window snapshot, including all seven semantic ML features, unit, missingness, coverage, version, and evidence references. |
| `classification_predictions` | Model-versioned classified or abstained result with scores/coverage/time. Composite keys require the referenced feature snapshot to belong to the same user and subscription. |
| `recommendations` | User-controlled recommendation draft/status tied to optional subscription, feature snapshot, and prediction; rationale and evidence references are preserved. |
| `recommendation_feedback` | User-owned rating, correction, and reported action tied to that user's recommendation. A reported cancellation is not a confirmed cancellation. |
| `service_catalog` | Curated service/category, regions, descriptions, source, verification time, and availability. |
| `service_prices` | Traceable regional plan price, original currency and billing interval, source reference, and verification time. |
| `notifications` | User-owned scheduled delivery with dedupe key and delivery state. |
| `action_approvals` | User approval state for guidance/action workflows; does not execute cancellations or payment actions. |
| `agent_runs` | Minimal audit metadata for AI/ML workflow execution; `input_ref`/`audit_ref` are protected references, not prompt/document bodies. |
| `outbox_events` | Durable transactional work item with event type, aggregate, JSON payload, retry and processing metadata. A unique producer-supplied idempotency key prevents duplicate events. |

All user-owned dependent references use composite foreign keys that include `user_id`, preventing a row for one user from pointing at another user's subscription, device, connection, feature snapshot, prediction, or recommendation. Shared catalog/merchant records are global by design. Add authorization checks using the authenticated principal in Spring services and repositories as well; database constraints do not replace read-access authorization or row-level security.

## ER diagram

```mermaid
erDiagram
  users ||--o{ devices : owns
  users ||--o{ consents : grants
  users ||--o{ connections : authorizes
  users ||--o{ subscriptions : tracks
  merchants ||--o{ subscriptions : identifies
  users ||--o{ evidence : owns
  subscriptions o|--o{ evidence : supports
  connections o|--o{ evidence : sourced_from
  users ||--o{ usage_daily : observes
  devices ||--o{ usage_daily : measures
  merchants ||--o{ usage_daily : identifies
  users ||--o| user_preferences : declares
  subscriptions ||--o{ subscription_features : snapshots
  subscription_features ||--o{ classification_predictions : evaluated_as
  subscriptions ||--o{ classification_predictions : classified_for
  subscriptions o|--o{ recommendations : informs
  subscription_features o|--o{ recommendations : grounds
  classification_predictions o|--o{ recommendations : informs
  recommendations ||--o{ recommendation_feedback : receives
  merchants o|--o{ service_catalog : represented_by
  service_catalog ||--o{ service_prices : priced_by
  users ||--o{ recommendations : receives
  users ||--o{ notifications : receives
  users ||--o{ action_approvals : controls
  users ||--o{ agent_runs : audits
  outbox_events {
    uuid id PK
    string idempotency_key UK
  }
```

## Synthetic fixtures

`seeds/test_data.sql` is marked synthetic and uses reserved `.test` emails, synthetic merchant names, fixture-only references, and illustrative predictions. It covers two users, several merchants, monthly/annual/weekly cycles, active/trial/possible/cancelled states, evidence references, partial and absent usage, measured zero versus `NULL`, preferences, classified and abstained pipeline rows, recommendations, and catalog/notification/audit examples. Synthetic predictions are plumbing examples and are not model results or evidence of model quality.

After migrations, load fixtures with:

```sh
psql -v ON_ERROR_STOP=1 -d fortis -f database/seeds/test_data.sql
```

Load the seed once per fresh test database. Re-running it intentionally fails on primary/unique constraints instead of silently duplicating fixtures.

## Verification

Check PostgreSQL and the resulting table count:

```sh
pg_isready -d fortis
psql -d fortis -c "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' ORDER BY table_name;"
psql -d fortis -c "SELECT count(*) AS fortis_tables FROM information_schema.tables WHERE table_schema = 'public' AND table_type = 'BASE TABLE' AND table_name IN ('users','devices','consents','connections','merchants','subscriptions','evidence','usage_daily','recommendations','notifications','action_approvals','agent_runs','user_preferences','subscription_features','classification_predictions','recommendation_feedback','service_catalog','service_prices','outbox_events');"
```

After loading fixtures, inspect usage nullability and prediction/feature joins:

```sql
SELECT observed_seconds, coverage FROM usage_daily ORDER BY day, id;
SELECT p.prediction_status, p.predicted_class, p.abstention_reason,
       p.user_id = f.user_id AND p.subscription_id = f.subscription_id AS feature_owner_matches
FROM classification_predictions p
JOIN subscription_features f ON f.id = p.feature_snapshot_id;
```

Recommended integration checks: invalid subscription state rejection, cross-user composite-FK rejection, duplicate evidence hash rejection, numeric precision, `NULL` versus zero, valid/invalid prediction-to-feature binding, notification dedupe, and Flyway migration order/checksum validation.

For this revision, all six migrations were applied in order to a fresh disposable PostgreSQL 18.6 cluster. The synthetic seed loaded, and manual SQL checks confirmed 19 tables, matching prediction/feature ownership, measured-zero versus unknown usage, exact monetary storage, invalid state rejection, cross-user evidence rejection, duplicate evidence rejection, mismatched prediction snapshot rejection, service-price uniqueness with a `NULL` interval count, and outbox idempotency-key rejection.

## Deliberate boundaries and limitations

- Currency codes are syntax-checked as three uppercase letters. Enforcing membership in the changing ISO 4217 list requires a controlled reference-data table or application validation.
- PostgreSQL constraints enforce relational tenant ownership, but row reads still require Spring authorization; no RLS policy is installed by these migrations.
- `evidence_ref`, token references, source references, and audit references must point to encrypted/controlled storage and be removed by the retention/deletion workflow. This schema does not provision object storage or encrypt external objects.
- State vocabulary and confidence conventions are schema-level defaults from the architecture and should be versioned with API contracts.
- The fixture dataset does not establish real classifier accuracy or represent production prices or people.
- These files create the 19 requested product tables; they do not install pgvector, a backend, OAuth providers, or an ML model.
