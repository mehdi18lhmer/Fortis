# Fortis database guide

Fortis helps users understand subscriptions from sources they authorize. PostgreSQL keeps the canonical records. Spring Boot checks users, consent, validation and transactions; Python receives authorized inputs and returns analysis. The database does not make payments or cancel subscriptions.

Twenty-two ordered migrations create and harden the PostgreSQL schema. V1–V18 are the canonical history; V19–V22 add privacy/provenance, delivery and identity integrity, retention and reminder ownership, and provider news. Fresh installs and canonical V1–V18 upgrades use normal Flyway startup. An exact released competing V1–V13 history requires the separately reviewed conversion described in [database/compatibility/README.md](database/compatibility/README.md). Unknown or partial histories are rejected. For commands and test boundaries, see [database/README.md](database/README.md).

## The 33 tables

| Table | What it stores |
|---|---|
| `users` | Account identity, locale, timezone and default currency |
| `devices` | User-owned devices and revocation information |
| `consents` | Source/purpose grants, scope, policy version and revocation |
| `connections` | Authorized provider accounts, sync state and protected-token references |
| `merchants` | Shared canonical merchant names and app identifiers |
| `subscriptions` | Canonical user subscription claims, original price/currency/cycle, renewal and lifecycle state |
| `evidence` | Source provenance, protected-content references, receipt status and deduplication keys |
| `evidence_texts` | Bounded pasted receipt text staged separately for retention/deletion |
| `subscription_charges` | Actual billed amounts supported by evidence, separate from public plan prices |
| `usage_daily` | Observed daily activity on one owned device, with coverage |
| `service_identity_map` | Explicit app/service-to-subscription mappings |
| `user_preferences` | Declared interests and optional context, with a version |
| `questionnaire_responses` | Revision history of per-subscription answers |
| `analysis_runs` | Deterministic coordinator requests, versions and execution status |
| `analysis_results` | Financial, usage and monitoring results from a run |
| `value_assessments` | Versioned policy labels, input links and reason codes |
| `recommendations` | Validated suggestions, producing-run links, explanations and evidence |
| `recommendation_feedback` | User ratings, corrections and reported actions |
| `service_catalog` | Curated services and regional availability |
| `research_findings` | Proposed/verified plan, price, tax and alternative claims with dated sources |
| `notifications` | Scheduled delivery and deduplication state |
| `action_approvals` | Explicit decisions linked to an owned recommendation/subscription |
| `agent_runs` | Agent/model/prompt/tool versions, protected references, inputs and execution outcome |
| `outbox_events` | Versioned durable work with stable event keys and retry metadata |
| `reminders` | Unique logical renewal/trial/price-change reminder occurrences |
| `email_scan_runs` | Initial/manual/scheduled inbox scans and cursors |
| `email_message_refs` | Minimal provider message identities and processing outcomes |
| `discovery_candidates` | Proposed extractions awaiting user confirmation or correction |
| `chat_sessions` | Owned conversations and retention deadlines |
| `chat_messages` | Conversation metadata, content references, called tools and producing-run links |
| `chat_message_contents` | Separated bounded message text with a 90-day default retention deadline |
| `recommendation_sources` | User-scoped relational citations to evidence and research findings |
| `chat_message_sources` | User-scoped citations to evidence, research, assessments and recommendations |

The previous `subscription_features`, `classification_predictions` and `service_prices` tables are superseded by analysis/results, deterministic value assessments and research findings under [ADR 0004](docs/adr/0004-four-agents-groq-value-policy.md). There is no custom neural network in V1.

## How ownership works

A primary key uniquely identifies a row. A foreign key points to another existing row. Fortis uses UUID primary keys and composite foreign keys such as `(user_id, subscription_id)`, so Alice's evidence cannot point to Bilal's subscription.

Optional links need care: PostgreSQL skips a composite foreign-key check if any referencing column is NULL. Separate owner checks prevent a missing subscription ID from allowing another user's assessment or agent run. Subscription, assessment and analysis links also agree when supplied. The backend still authenticates users and scopes every query; foreign keys do not prevent reading another user's rows.

## Receipt to confirmed subscription

1. The authenticated backend stores evidence and a protected-content reference. Repeated receipt keys are unique per user. Gmail scans additionally require active EMAIL_RECEIPT/DISCOVERY consent bound to both the connection and scan.
2. The Discovery Agent proposes extracted fields; the backend saves a `discovery_candidates` row at `PENDING_USER_REVIEW` and records its producing run.
3. Unknown fields stay unknown. A proposal does not silently become a canonical subscription.
4. The user confirms/corrects it. One backend transaction stores the review, canonical subscription and any resulting outbox event.
5. A confirmed receipt creates a `subscription_charges` row only when it contains an explicit amount, currency and payment date; this records the user's confirmed receipt claim, not independent bank settlement. Public plan-price findings never overwrite it. The unique evidence index makes confirmation idempotent.

The Spring Boot receipt path persists evidence, receipt text, outbox work and discovery proposals in PostgreSQL. Gmail OAuth and inbox scanning remain separate integrations; the schema rejects Gmail scan work without active, bound consent.

## Usage and the value policy

`NULL` observed seconds means unknown. `0` is a measured zero, interpreted with the device/window coverage; partial coverage is not complete personal usage. Missing activity must never be described as non-use.

The backend stores deterministic analyzer results in `analysis_results`. A versioned Python policy combines cost, available usage and questionnaire answers into `HIGH`, `MODERATE`, `LOW` or `INSUFFICIENT_EVIDENCE`. `value_assessments` stores the label, policy version, reasons, coverage quality and input links. The dashboard and Chatbot should read the same stored assessment. An LLM does not decide or override that label.

## Recommendations, approvals and audit

The Recommendation Agent proposes an allowed suggestion; deterministic validators check its facts. A stored recommendation can link back to its producing `agent_runs` row, which identifies the analysis, assessment, model, prompt, implementation version and protected input/output snapshots. A deterministic fallback can retain its attempted run or omit an LLM link.

An approval targets an owned subscription, recommendation, or both. If both are present, their subscriptions must agree. Pending approvals have no decision/approval time; rejected or expired decisions have only `decided_at`; approved/completed/failed guidance has equal `decided_at` and `approval_at`. Decisions cannot predate creation. Approval records do not execute external actions, and a reported cancellation is not proof of cancellation.

Runs distinguish success, failure, validator rejection, timeout, fallback and abstention. Abstention requires a reason. Agent audit records store protected references rather than private prompts or document bodies. Pasted receipt text and chat text are isolated in retention-controlled tables. The current receipt path stores no external object; any future connector that does must provide a deletion adapter before it is enabled.

## Research and asynchronous work

`research_findings` begins at `PENDING_VERIFICATION`. A verified finding requires a verification time, source URL, country, retrieval time and expiration; consumers must check freshness. Community findings are context, never billing facts. Verification is an explicit backend workflow. Recommendation citations are also recorded in `recommendation_sources`, with foreign keys to evidence or research rows.

An outbox row is written in the same transaction as its business change. It has an `event_type`, positive `payload_version`, stable producer `idempotency_key`, safe ID-only payload and `user_id` for account-owned work. Account deletion cascades those events. Reminder events are deferred until `due_at`; the delivery worker checks reminder/subscription state and active `NOTIFICATIONS` consent, then records attempts and sends through `ReminderNotificationSender`. The adapter is not configured, so production delivery requires an approved push/email provider. Terminal events are removed after configurable retention; pending events are never eligible. The detailed event/transaction table lives in [database/README.md](database/README.md#outbox-contract-and-producer-transactions).

V12 normalizes stored email with `lower(trim(email))` and enforces a unique `lower(email)` index. If old accounts collide under that rule, migration stops and asks for explicit account reconciliation; it never merges or deletes them. The current auth fixture uses UUIDs, so email registration/login is not yet present. Every table with `updated_at` uses a PostgreSQL trigger: meaningful row changes set database time; timestamp-only/no-op updates preserve the prior value.

Account deletion is `DELETE /v1/me` (authenticated and target derived only from the principal), with `POST /v1/privacy/delete-request` kept as a backward-compatible alias. It is an idempotent hard delete returning 204; database cascades remove account-owned relational rows and outbox events. No external token vault or object-storage adapter is present to clean up external artifacts.

## Relationships

```mermaid
flowchart TD
    U[User] --> C[Consent and connections]
    C --> E[Evidence and message references]
    E --> D[Discovery candidate: proposed]
    D -->|user confirms| S[Canonical subscription]
    S --> A[Deterministic analysis results]
    Q[Questionnaire answers] --> V[Versioned value assessment]
    A --> V
    V --> G[Agent run: owned inputs and versions]
    R[Verified research findings] --> G
    G --> N[Validated recommendation]
    N --> P[User approval: owned target and decision time]
    S --> M[Unique reminder]
    M --> O[Transactional outbox]
    O --> W[Reminder delivery worker]
    W --> N[Approved push/email adapter required]
```

The reminder worker and delivery audit exist; external push/email delivery still requires an approved provider adapter. Source-dependent discovery candidates are removed when their source or confirmed subscription is deleted. Other optional audit links are cleared as documented; account deletion removes owned relational records and outbox events. External protected objects require their own cleanup adapter.

## Testing and fixtures

Run `PGDATABASE=fortis_test bash database/tests/run_tests.sh` against a fresh disposable database. It applies V1–V22, loads the seed twice, compares fixtures, and checks ownership, approvals, traceability, deduplication and V13 integrity behavior. `database/tests/v13_upgrade_test.sh` separately verifies the populated canonical V1–V18 to V22 upgrade. `LegacyMigrationCompatibilityIntegrationTest` uses disposable PostgreSQL 17 containers for fresh, canonical upgrade, exact legacy conversion with data, partial/unknown rejection, and resume/idempotency cases.

Fixtures use synthetic names, reserved `.test` emails, protected fixture references and illustrative outputs. `ON CONFLICT DO NOTHING` prevents duplicate insertion and preserves existing values; it does not refresh fixtures after they change. Use a new disposable database to test a new fixture definition.
