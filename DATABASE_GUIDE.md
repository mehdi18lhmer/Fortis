# Fortis Database Guide

This guide explains the Fortis database for teammates who know basic programming but are new to relational databases.

## How the database works

PostgreSQL is Fortis's durable system of record. The Spring Boot backend validates incoming data and writes it to PostgreSQL. The private Python service can receive a small, versioned set of model features, but PostgreSQL keeps the feature snapshot and the resulting prediction so the decision can be reviewed later.

The six SQL files in `database/migrations/` create the database in order: core records first, then usage, machine-learning data, recommendations, discovery and notifications, and finally workflow audit data. Database IDs are UUIDs. Most records belong to one user, and foreign keys make sure related records have the same owner.

## The 19 tables

| Table | What it stores |
|---|---|
| `users` | Fortis user identity references, locale, timezone, and default currency. |
| `devices` | A user's registered devices and their platform and revocation status. |
| `consents` | What source and purpose a user agreed to, the policy version, and when consent was revoked. |
| `connections` | A user's authorized source connection and its sync status. Secret tokens stay in protected storage; this table stores only a reference. |
| `merchants` | Shared canonical merchant names, aliases, app identifiers, and categories. |
| `subscriptions` | A user's subscription claim, merchant, plan, original price, billing cycle, renewal date, state, and confidence. |
| `evidence` | Protected references to receipts or other evidence, plus source and extraction details. It does not store full private documents. |
| `usage_daily` | Daily observed usage for a merchant on one of a user's devices. |
| `user_preferences` | A user's declared interests and optional context, with a preference version. |
| `subscription_features` | A versioned model input snapshot for one subscription and a defined date window. |
| `classification_predictions` | A model's class and scores, or an abstention reason, linked to the exact input snapshot. |
| `recommendations` | A user-facing suggestion, its explanation, evidence references, and presentation status. |
| `recommendation_feedback` | A user's rating, correction, or reported response to a recommendation. |
| `service_catalog` | Curated services, categories, supported regions, descriptions, and verification status. |
| `service_prices` | Source-verified plan prices with region, original currency, billing cycle, and verification time. |
| `notifications` | Scheduled user notifications and their delivery and duplicate-prevention status. |
| `action_approvals` | A user's approval decision for a guided action. It records approval; it does not execute a cancellation. |
| `agent_runs` | Minimal audit details about an AI or ML run, without storing private prompt contents. |
| `outbox_events` | Work for a background worker to process after a database transaction commits. Its idempotency key prevents duplicate event insertion. |

## Primary keys and foreign keys

A **primary key** is the unique ID for a row. For example, `subscriptions.id` identifies one subscription. Fortis uses UUIDs so IDs can be created by separate backend components without coordinating a number sequence.

A **foreign key** points to a row in another table. For example, `subscriptions.merchant_id` points to `merchants.id`, so a subscription cannot refer to a merchant that does not exist. `subscriptions.user_id` points to `users.id`, so every subscription has an owner.

Some foreign keys include both `user_id` and the related row ID. For example, evidence references a subscription using `(user_id, subscription_id)`. This makes the database reject evidence owned by Alice if it points to Bob's subscription. Prediction and recommendation links also check that the feature snapshot and prediction match both the owner and subscription.

## Main relationships

- One user can have many devices, consents, connections, subscriptions, evidence records, usage records, recommendations, and notifications.
- A merchant can appear in many subscriptions and usage records. Merchants and catalog entries are shared reference data, not user-owned records.
- Evidence can support a subscription and can come from a user's connection. Either link may be unknown, so it can be `NULL`.
- Each daily usage row belongs to one user, one of their devices, and one merchant.
- A subscription can have multiple feature snapshots over different windows or feature versions. A prediction uses one specific snapshot.
- A recommendation can refer to a subscription, feature snapshot, and prediction. Database constraints ensure those references agree.
- A recommendation can receive feedback from its owner. Catalog services can have multiple verified prices.

## Subscription usage: unknown is not zero

`usage_daily.observed_seconds` is nullable. `NULL` means Fortis does not know the amount of usage, perhaps because no device was connected or coverage was partial. `0` means Fortis actually measured the device and observed zero seconds for that merchant during that day. Treating these values differently prevents missing data from being described as non-use.

The `coverage` column adds context such as `PARTIAL`, `STALE`, or `ADEQUATE_FOR_WINDOW`. Coverage is limited to the monitored sources and window; it does not claim that Fortis saw every device or all of a person's activity.

## ML features and predictions

`subscription_features` stores the seven named semantic inputs for a particular subscription and date window:

1. `monthly_equivalent_price`
2. `monthly_usage_hours`
3. `weekly_usage`
4. `usage_frequency`
5. `price_change_indicator`
6. `interest_relevance_score`
7. `subscription_duration`

It also stores the feature version, evidence references, coverage, and `missingness_mask`. An unknown feature remains `NULL`; the mask tells the pipeline which values were missing. `weekly_usage_unit` records whether the weekly value means hours or sessions.

The Spring Boot backend validates and saves a feature snapshot before sending its selected values to the private Python inference service. The service returns a model version and either `HIGH_VALUE_USAGE`, `MODERATE_VALUE_USAGE`, or `LOW_VALUE_USAGE`, with class scores, or it abstains. `classification_predictions` stores that output and links it to the same user's subscription and exact feature snapshot. Synthetic fixtures demonstrate data flow only; they are not trained model results.

## Recommendations and approvals

`recommendations` stores the suggestion type, readable rationale, evidence references, and status such as `DRAFT` or `PRESENTED`. Its optional links preserve which subscription and model data informed the suggestion. `recommendation_feedback` captures what the user thought or reported doing. A reported cancellation is not proof that a subscription was cancelled.

`action_approvals` records whether the user approved a guided action. Fortis still requires a supported, separately implemented workflow to carry out any external action. `agent_runs` provides a minimal audit trail, and `outbox_events` records work that should be retried safely by a worker.

## Example data flows

### Receipt to subscription

1. A user grants receipt discovery consent in `consents` and connects a source in `connections`.
2. The backend stores a protected receipt reference and provenance in `evidence`.
3. After validation, it creates or updates a `subscriptions` row linked to a shared `merchants` row.

### Device usage to a prediction

1. A user gives usage consent and registers a `devices` row.
2. The backend stores observed daily seconds in `usage_daily`, with explicit coverage.
3. A feature pipeline saves a versioned row in `subscription_features`.
4. The model returns a class or abstention; the backend saves it in `classification_predictions`.

### Prediction to a user decision

1. The recommendation workflow saves an evidence-linked row in `recommendations`.
2. Fortis schedules a reminder in `notifications` or records an approval request in `action_approvals`.
3. The user can provide a rating or correction in `recommendation_feedback`.
4. Any asynchronous work is added to `outbox_events` in the same transaction as the related update, then a worker processes it using the unique idempotency key.

## Why PostgreSQL?

Fortis needs durable relationships between users, subscriptions, sources, and model outputs. PostgreSQL provides foreign keys and check constraints to protect those relationships, transactions for saving related changes together, JSONB for structured metadata, and indexes for common lookups. It also supports `NUMERIC` for exact monetary amounts and `TIMESTAMPTZ` for unambiguous event times.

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
    connections o|--o{ evidence : sources
    users ||--o{ usage_daily : observes
    devices ||--o{ usage_daily : measures
    merchants ||--o{ usage_daily : identifies
    users ||--o| user_preferences : declares
    subscriptions ||--o{ subscription_features : snapshots
    subscription_features ||--o{ classification_predictions : inputs
    subscriptions ||--o{ classification_predictions : classifies
    subscriptions o|--o{ recommendations : informs
    subscription_features o|--o{ recommendations : grounds
    classification_predictions o|--o{ recommendations : informs
    recommendations ||--o{ recommendation_feedback : receives
    merchants o|--o{ service_catalog : describes
    service_catalog ||--o{ service_prices : lists
    users ||--o{ recommendations : receives
    users ||--o{ notifications : receives
    users ||--o{ action_approvals : decides
    users ||--o{ agent_runs : audits
    outbox_events {
        uuid id PK
        string idempotency_key UK
    }
```

`outbox_events` is not connected with a foreign key because its `aggregate_id` can identify different kinds of records. Its unique `idempotency_key` identifies each event request and prevents a producer retry from inserting the same event twice.
