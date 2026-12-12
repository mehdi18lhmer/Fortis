# Fortis PostgreSQL database

PostgreSQL is Fortis's canonical store behind Spring Boot. Python receives authorized data and returns analysis; it never connects to this database. The schema follows [ARCHITECTURE.md](../ARCHITECTURE.md) §6 and [ADR 0004](../docs/adr/0004-four-agents-groq-value-policy.md): deterministic value assessments replace the old MLP features and predictions. See [DATABASE_GUIDE.md](../DATABASE_GUIDE.md) for a teammate-friendly explanation.

## Migration boundary: fresh database

V1–V7 replace the initial schema and are intended for a fresh database. V1–V18 are the preserved canonical lineage. Do not repair Flyway checksums to make a different schema appear upgraded.

`V8__ownership_and_traceability.sql` adds integrity and audit links to the replacement V1–V7 schema without changing those files further. It does not convert the old MLP schema. It validates existing rows: orphaned, cross-user, NULL or ambiguous approval targets, missing legacy decision timestamps, duplicate discoveries, or invalid money require reconciliation before V8. Recognized legacy approval targets are copied to typed links; legacy agent implementation versions are explicitly marked `legacy-unrecorded`. New runs must supply an `agent_version`.

Use Flyway in application environments so applied versions and checksums are recorded:

```sh
flyway -url='jdbc:postgresql://localhost:5432/fortis' \
  -user='fortis' -password="$FORTIS_DB_PASSWORD" \
  -locations='filesystem:database/migrations' migrate
```

The schema targets PostgreSQL 17, matching `infra/docker/docker-compose.yml`. It needs no pgvector extension. `gen_random_uuid()`, JSONB, partial indexes, `NULLS NOT DISTINCT`, and column-specific `ON DELETE SET NULL` are used.

| Migration | Records |
|---|---|
| V1 | Identity, consent, connections, merchants, subscriptions, evidence, retained pasted receipt text, actual charges |
| V2 | Device-owned daily usage and explicit service-to-subscription mappings |
| V3 | Preferences, questionnaires, deterministic analysis runs/results, value assessments |
| V4 | Recommendations and user feedback |
| V5 | Curated catalog, proposed/verified research findings, notifications |
| V6 | Approvals, agent audit runs, outbox, logical reminders |
| V7 | Email scans/message references, discovery candidates, chat sessions/messages |
| V8 | Approval targets/timestamps, owner-safe input/output links, abstention, deduplication, deletion fixes, finite money, outbox payload versions |
| V9 | `subscriptions.next_renewal_basis`: where the renewal date came from (evidence, user, estimate). NULL = not recorded, so no reminder |
| V10 | Consents: at most one active consent per (user, source, purpose) (unique partial index), history index, `scope_json` must be an object |
| V11–V18 | Canonical main history: Gmail, research, workflows, voice, usage, Outlook, reminders and forwarding |
| V19 | Gmail consent binding, relational citations, additive retained chat content, owned outbox rows |
| V20 | Receipt payment-date extraction support, case-insensitive email uniqueness, notification attempt metadata, terminal outbox retention indexes, shared `updated_at` triggers |
| V21 | Correct chat-content retention deadlines and enforce reminder-to-owned-outbox event links |
| V22 | Provider news tables and `NEWS_CHECK` workflow support |

For a disposable fresh database, apply every file in version order. The test runner below does this and refuses a nonempty public schema. **The Spring Boot backend applies these migrations with Flyway when it starts** (`backend/core/pom.xml` copies this directory into the jar as `classpath:db/migration`), so the local Docker database starts empty and gets its schema on the first backend run. The backend's Testcontainers tests apply the same files to a throw-away PostgreSQL 17 on every test run.

## Repeatable verification

Create a disposable empty database using a PostgreSQL administrator, then run from the repository root:

```sh
createdb fortis_test
PGDATABASE=fortis_test bash database/tests/run_tests.sh
```

Normal libpq settings (`PGHOST`, `PGPORT`, `PGUSER`, `PGDATABASE`, `PGPASSFILE` or `PGPASSWORD`) select the server and credentials. Use local secret storage; do not commit credentials. The runner does not create/drop databases or erase schemas. It applies each migration in version order in a transaction, loads the synthetic seed twice, checks every current table and unchanged fixture values, and runs rollback-only ownership/traceability/V13 assertions. `database/tests/v13_upgrade_test.sh` uses a separate fresh disposable database, applies the canonical V1–V18 history, inserts legacy chat messages, then applies V19–V22 and verifies the V21 retention repair and V22 provider-news schema. Use a new empty database for another full run.

The suite covers cross-user approval/recommendation/run references, mismatched subscriptions and analysis snapshots, approval timestamps, abstention, duplicate evidence/messages/candidates/reminders/outbox keys, payload versions, NaN prices, unknown versus measured-zero usage, seed reruns, proposal states, Gmail consent/revocation, normalized citation deduplication, case-insensitive email uniqueness, `updated_at`, and source/subscription/account deletion. Backend integration tests cover delivery retries, charge persistence, cleanup, email identity, timestamps and account deletion. Tests check the expected constraint where needed so an unrelated fixture error cannot count as a pass.

To rerun just the assertions against an already seeded disposable database:

```sh
psql -X -v ON_ERROR_STOP=1 -d fortis_test -f database/tests/constraints_test.sql
psql -X -v ON_ERROR_STOP=1 -d fortis_test -f database/tests/traceability_test.sql
```

## Ownership, approvals and AI traceability

User-owned links use composite foreign keys with `user_id`. Independent owner keys cover optional references where a nullable third column would otherwise bypass a foreign key under PostgreSQL's `MATCH SIMPLE` rules. Scan references also match the connection; Gmail scans require active EMAIL_RECEIPT/DISCOVERY consent bound to the connection, and revocation cancels active scans. Assessment references match the subscription and analysis run when those links are supplied. Recommendation and chat citations use normalized source tables. Backend authentication and scoped read/write queries are still required; no row-level security policy is installed.

Approvals target `subscription_id`, `recommendation_id`, or both. Both targets must share the owner and subscription. Deleting a target deletes its dependent approvals. `target_id` is removed by V8.

| Approval status | `decided_at` | `approval_at` |
|---|---|---|
| PENDING | NULL | NULL |
| REJECTED / EXPIRED | Required | NULL |
| APPROVED / COMPLETED / FAILED | Required | Required, equal to `decided_at` |

A decision cannot predate creation. Completion/failure preserves the original affirmative decision time. These rows record user decisions about guidance; they do not authorize or execute a cancellation/payment action by themselves.

`agent_runs` records the role, model ID, prompt version, implementation version, tool names and tool versions, request ID, status, latency, and protected input/output/audit references. `ABSTAINED` requires a nonblank `abstention_reason`; other statuses have no abstention reason. Optional input links identify owned evidence, subscription, analysis run, and assessment. Global public-research runs can omit `user_id`, but cannot point to private input rows.

`discovery_candidates.agent_run_id`, `recommendations.agent_run_id`, and `chat_messages.agent_run_id` identify producing calls. Recommendation links must agree with the run's subscription/assessment when supplied; discovery evidence must agree with the run's evidence. Deterministic templates may have no producing LLM run, or reference a `FALLBACK_USED` attempt. Input/output references should identify immutable, retention-controlled snapshots of the full authorized request/response. Foreign keys identify records; they do not freeze mutable records or provision protected storage. Producers must keep duplicated model/prompt/policy metadata consistent and validate role/tool permissions.

Example approval-to-input trace:

```sql
SELECT a.id AS approval_id, a.status, r.id AS recommendation_id,
       g.agent_role, g.model_id, g.prompt_version, g.agent_version,
       g.status AS run_status, g.input_ref, g.output_ref,
       g.analysis_run_id, g.assessment_id
FROM action_approvals a
JOIN recommendations r ON (r.user_id, r.id) = (a.user_id, a.recommendation_id)
LEFT JOIN agent_runs g ON (g.user_id, g.id) = (r.user_id, r.agent_run_id)
WHERE a.user_id = '00000000-0000-4000-8000-000000000001';
```

## Proposals, retention and money

Discovery starts in `discovery_candidates` at `PENDING_USER_REVIEW`; a confirmed/corrected candidate requires a review time and a subscription link. Confirmation and canonical subscription changes belong in one backend transaction. Research starts at `PENDING_VERIFICATION`; `VERIFIED` requires a verification timestamp, and consumers must also check `expires_at`, source, plan and country. Community sources are context, never price/tax facts. Actual billed amounts remain in `subscription_charges`; public findings do not overwrite them.

Source-dependent discovery candidates are deleted when their evidence, message, or confirmed subscription is deleted. If a candidate has both source links, deletion of either source deletes it. Recommendation and chat citations use user-scoped foreign keys. Authenticated `DELETE /v1/me` deletes the principal's account and cascades owned relational data and outbox rows; `POST /v1/privacy/delete-request` remains a compatible alias. Repeating deletion returns 204. The scheduled retention worker removes expired receipt/chat contents and expired chat sessions; receipt provenance remains marked `REDACTED`.

Receipt confirmation inserts one `subscription_charges` record only when the user-confirmed receipt includes validated decimal amount, currency and explicit payment date. `charge_date` is distinct from renewal date and receipt intake time. The unique evidence index prevents duplicate charge rows; rejected receipts and receipts without a payment date create none.

Money uses finite, nonnegative `NUMERIC(19,4)`, never float. Original currency/cycle are retained; currency checks validate three uppercase letters, not ISO registry membership. `usage_daily.observed_seconds = NULL` means unknown; `0` means an explicitly measured zero, interpreted with coverage. Usage event IDs deduplicate per user and device/source. Dates are source-local billing dates; event/audit timestamps are `TIMESTAMPTZ`. Bounded `evidence_texts` and `chat_message_contents` stage private text separately with expiry deadlines; agent audit rows keep references, never private prompt/document bodies.

## Outbox contract and producer transactions

These are the producer contracts. The schema does not install workers or automatically emit business events. The Spring Boot receipt, discovery, analysis and reminder paths use PostgreSQL repositories and insert business changes and outbox events in the **same transaction**.

| Event type | Business transaction | Stable idempotency key | Version-1 payload fields |
|---|---|---|---|
| EvidenceReceived | Store new evidence and protected-content reference | `evidence:<evidence-id>:received` | `user_id`, `evidence_id` |
| DiscoveryCandidateConfirmed | Confirm review and create/update canonical subscription | `candidate:<candidate-id>:confirmed` | `user_id`, `candidate_id`, `subscription_id` |
| AnalysisRequested | Insert the unique user/request analysis run | `analysis:<analysis-run-id>:requested` | `user_id`, `analysis_run_id` |
| ValueAssessmentStored | Store a versioned deterministic assessment | `assessment:<assessment-id>:stored` | `user_id`, `assessment_id`, `subscription_id` |
| RecommendationValidated | Persist a validator-approved recommendation | `recommendation:<recommendation-id>:validated` | `user_id`, `recommendation_id` |
| ReminderQueued | Create/queue the unique logical reminder and link its outbox row | `reminder:<reminder-id>:queued` | `user_id`, `reminder_id` |

Each event carries `payload_version = 1`; the column rejects nonpositive versions. User-owned events also persist `user_id`, so account deletion removes pending work before it can be retried. `event_type` remains extensible (the seed's `SyntheticFixtureCreated` is fixture-only). A worker dispatches by event type/version and rejects unsupported versions without guessing. Payloads contain IDs and safe metadata, never raw receipts, prompts, tokens or documents.

Raw pasted-receipt and chat-message text live in separate bounded tables with 90-day default deadlines. The scheduled `DataRetentionWorker` deletes expired text; expired pasted receipts are marked `REDACTED`, and expired chat sessions are removed. `POST /v1/privacy/delete-request` performs an authenticated hard deletion of the user's relational account data and cascades owned outbox rows.

The producer reuses its original event key on retries; changing payload versions must not create a second logical event. Use the uniqueness constraint plus the business identity (for reminders: user/subscription/kind/target date/lead days). Reminder event `available_at` is set to its local-time-derived `due_at`. The delivery worker rechecks reminder state, subscription expiry/cancellation and active `NOTIFICATIONS` consent, persists notification attempts, uses `reminder:<id>` as a stable provider idempotency key, retries failures with bounded exponential backoff, and marks terminal failures in reminder and notification state. No push/email provider is configured; events remain pending until an approved `ReminderNotificationSender` adapter is installed. Processing is at least once with best-effort delivery deduplication; it is not end-to-end exactly once. Deletion/cancellation suppresses obsolete queued work.

Terminal outbox rows (successful or permanently failed, indicated by `processed_at`) are retained for `${FORTIS_OUTBOX_RETENTION}` (default 30 days), then deleted in bounded batches using `FOR UPDATE SKIP LOCKED`. Pending and actively leased work has `processed_at IS NULL` and is never eligible. Reminder and notification history remains after outbox cleanup. Account deletion cascades user-owned events independently.

V20 makes PostgreSQL the sole `updated_at` authority for subscriptions, user preferences, recommendations, service identity mappings and reminders. A shared trigger sets the timestamp for changed business columns and preserves it on no-op updates. Emails are stored lowercased and trimmed, with a unique index on `lower(email)`. Migration preflight stops if old values collide; operators must reconcile accounts manually and retry, with no automatic merge or deletion. Authentication uses the configured OIDC provider; email normalization here does not introduce a password store.

## Synthetic fixtures

After all migrations, load `database/seeds/test_data.sql` with `psql -X -v ON_ERROR_STOP=1 -f ...`. Reserved `.test` users, synthetic merchants, fixture references and illustrative assessments are not real users, prices or model-quality evidence.

The seed uses `ON CONFLICT DO NOTHING`. Rerunning avoids duplicates and leaves existing rows unchanged, including stale or manually changed fixture values. It is not a fixture refresh or a production upsert. To test changed fixture definitions, create a new disposable database. The rerun test compares all table contents and deliberately verifies preservation of an existing changed value.

## Existing deployments and merge lineage

Versions V1–V18 retain the canonical lineage; V19–V22 are the current continuation. Deployment behavior differs by history:

| Database state | Expected behavior |
|---|---|
| Fresh empty database | Spring Flyway applies V1–V22 in order. |
| Exact canonical V1–V18 | Normal Flyway startup applies V19–V22. |
| Exact released competing V1–V13 history | Take a verified backup, run the explicit preflight and reviewed converter in [compatibility instructions](compatibility/README.md), then deploy. Converter preserves original history in an audit record and runs canonical migrations. |
| Partial, unknown, modified, or otherwise mismatched history/schema | Stop. Normal Flyway and converter reject it; manually reconcile with a database owner and reviewed plan. Never use `repair` or delete migration rows to bypass validation. |

The converter is deliberately not a Flyway migration: it recognizes only one exact history and schema fingerprint and asks for the exact database name. Its transaction checks and reconciles the known schema differences, snapshots original legacy history, and only then remaps the three verified integrity history records to V19–V21. Read its backup, invocation, verification, and recovery steps before use. Never target a shared or production database during tests.

Preflight stops for duplicate normalized emails, active Gmail connections without a matching Gmail discovery consent, conflicting outbox owner aliases, and invalid reminder-to-event links. Resolve those records explicitly before deployment; no user data or history is silently discarded. Usage event uniqueness remains user-wide as required by the existing ingestion contract. Existing chat reads/writes remain compatible with the inline column; database triggers mirror its retained content, and cleanup clears both copies. Chat session defaults remain 30 days and existing shorter deadlines are preserved. The current notification delivery worker remains the sole reminder consumer. POST privacy deletion retains explicit confirmation; DELETE /v1/me is an authenticated idempotent alias.
