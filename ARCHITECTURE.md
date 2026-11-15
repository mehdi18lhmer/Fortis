# FORTIS — System Architecture & Implementation Contract

> **Audience:** Claude (coding assistant), engineers, designers, and project collaborators.  
> **Document type:** Implementation handoff / architecture source of truth.  
> **Edition:** 2026-11-14, integrated from the Fortis V3 blueprint and the two AI/ML team documents.  
> **Status:** Planned system, **not** a statement that any integration, model, or feature is already implemented.

## 0. Instructions for Claude and the Development Team

**Read this document before generating code, changing architecture, or proposing new features.** Build the system described here, not an imagined banking app or browser-activity product.

1. **Fortis is an independent subscription-intelligence product, not a bank.** Do not add a ledger, card issuer, bank transfer service, payment blocking, or a dependency on banking APIs unless explicitly requested later.
2. **There is no browser extension.** Do not implement Chrome/Firefox extensions, website visit monitoring, browser history, tab-focus tracking, or billing-page DOM scraping. These were deliberately removed from the plan.
3. **One primary React Native/Expo mobile app**, **one Java Spring Boot modular-monolith backend** as the source of truth, **one PostgreSQL database**, and **one private Python FastAPI AI/ML service**. Android native monitoring is optional and permission-gated. An optional Tauri/Rust desktop companion belongs to phase 2, not the MVP's critical path.
4. **Two LLM agents only:** Discovery Agent and Recommendation Agent. A supervised MLP classification model is **not** a third LLM agent. The Usage Analyzer, Financial Analyzer, Monitoring Engine, recommendation-policy/ranking engine, and orchestrator are deterministic code/workflows.
5. **No invented facts:** an invoice is evidence of a claim; an installed app is not evidence of payment; missing usage is **unknown**, not zero; a cancellation request is not a confirmed cancellation; projected savings are not achieved savings.
6. **User control first:** opt-in per data source/purpose, revocation, provenance, explainable recommendations, clear uncertainties. No automatic subscription cancellations or payment blocks.
7. **Contract-first:** agree on canonical JSON schemas, enums, nullability, currencies, dates, consent, and source coverage before implementing model training or integrations.
8. **Implement in vertical slices:** first demonstrate `synthetic/test receipt -> validated subscription -> PostgreSQL -> renewal reminder / conservative recommendation -> mobile UI`. Do not block the first demo on Gmail approval, a trained neural network, Android privileges, or desktop monitoring.
9. **Do not fabricate completed work.** Inspect the repository, state what actually exists, create migrations/tests, and call an integration “working” only after an end-to-end test.
10. **When a detail is not settled,** use an explicitly marked, replaceable design default (see §20) instead of silently treating a proposal as an approved product requirement.

### Decision priority

If descriptions conflict, use this order:

1. Latest explicit product decision: **no browser extension** and **bank-independent subscription intelligence**.
2. `Fortis_Integrated_Technical_Blueprint_v3.pdf` (integrated architecture).
3. `Fortis_Neural_Network_Classification_Overview.docx` (MLP and recommendation design).
4. `Fortis_Model_vs_APIs_One_Month_Plan.docx` (parallel team schedule).
5. `Fortis_Technical_Blueprint_No_Browser_Extension_v2.pdf` and older blueprint for non-conflicting technical detail.

All proposed contracts, service boundaries, paths, and schemas **below** are implementation recommendations unless identified as fixed product decisions.

---

## 1. Product Vision

**Fortis helps users discover, understand, monitor, and make decisions about their subscriptions using sources they explicitly authorize, without requiring a bank connection.**

The app should:

- Discover likely subscriptions from receipts, invoices, forwarding addresses, uploaded documents, and available provider-authorized APIs.
- Show the merchant, plan, billed amount/currency, billing period, next expected renewal, evidence, last sync, and uncertainty.
- Compute monthly-equivalent and annual-equivalent costs **without losing original amounts or currencies**.
- Measure **observed** usage from specifically permitted apps/devices (Android pilot; desktop later), with device/time-window coverage clearly labeled.
- Alert on renewals, trial-to-paid conversions, price changes, stale connections, and possible duplicate plans.
- Classify eligible existing subscriptions into `HIGH_VALUE_USAGE`, `MODERATE_VALUE_USAGE`, or `LOW_VALUE_USAGE` using a trained and evaluated supervised model, **or abstain when evidence is insufficient**.
- Recommend keep/review/consider cancel/consider replace, always with reasons and user control.
- Suggest **new services** that match user-declared interests or potentially suitable alternatives from a maintained catalog with traceable, region-appropriate prices.
- Accept user feedback, corrections, and action-status updates.

### Explicit non-goals

- No core banking, wallet, card issuance, bank transfer, or merchant/payment blocking.
- No universal knowledge of all charges or subscriptions.
- No universal merchant cancellation API or unsupported auto-cancellation.
- No browser extension, browsing history, full website usage monitoring, or billing-page scraping.
- No covert phone/desktop surveillance, keystrokes, unrestricted SMS collection, full notification ingestion, or reading arbitrary private files.
- No promise of complete iOS third-party app usage visibility.
- No claim that a classifier's three labels reflect objective human value; these are uncertain decision-support signals.

### User-facing value proposition

> “Fortis intelligently discovers and monitors subscriptions from the sources you choose, explains renewals and possible overspending, and helps you decide what to keep, review, or replace.”

---

## 2. Logical System Architecture

```mermaid
flowchart TB
  subgraph Sources[Authorized inputs — never assume all are available]
    Mail[Email receipt forwarding / Gmail / Outlook]
    Docs[User-uploaded PDF / image invoices]
    Prov[Documented provider-authorized APIs]
    Android[Android Kotlin usage collector — opt-in]
    Desktop[Optional desktop companion — phase 2]
    Interests[User-declared interests / preferences]
    Prices[Curated & verified service catalog / prices]
  end

  subgraph Backend[Spring Boot modular monolith — only system of record]
    Auth[Auth / tenant isolation / consent]
    Intake[Connector adapters + evidence intake + validation]
    Canon[Merchant matching + subscriptions + provenance]
    Rules[Usage / financial / monitoring analyzers]
    Orch[Event orchestrator / jobs / outbox]
    Rec[Recommendation policy + catalog ranking]
    Notify[Notifications / feedback / privacy controls]
  end

  subgraph PrivateAI[Private Python FastAPI AI/ML service]
    Discover[LLM Discovery Agent]
    Features[ML feature pipeline / inference validation]
    MLP[Supervised MLP classification model]
    Explain[LLM Recommendation Agent]
  end

  DB[(PostgreSQL — canonical records)]
  Queue[(Durable outbox + background worker)]
  Mobile[React Native / Expo app]

  Mail --> Intake
  Docs --> Intake
  Prov --> Intake
  Android --> Intake
  Desktop -. later .-> Intake
  Interests --> Auth
  Prices --> Canon
  Intake --> Auth
  Intake --> Orch
  Orch --> Discover
  Discover --> Canon
  Canon <--> DB
  Orch --> Rules
  Rules --> DB
  Rules --> Features
  Features --> MLP
  MLP --> Rec
  Rec --> Explain
  Explain --> Orch
  Orch <--> Queue
  Orch --> Notify
  Notify --> DB
  Auth <--> DB
  Mobile <-->|Authenticated public HTTPS API| Backend
```

**Trust boundary:** The mobile app calls **Spring Boot only**. Python endpoints are private service-to-service interfaces. Spring Boot checks users, permissions, evidence, state changes, and persistence; the LLM cannot directly access arbitrary users or execute irreversible external actions.

### Technology choices

| Layer | Target technology | Ownership / constraints |
|---|---|---|
| Mobile | React Native + Expo + TypeScript | Single user-facing mobile experience; Android native modules use an Expo development build, not Expo Go |
| Android usage | Kotlin `UsageStatsManager` native module | Optional; special OS permission; aggregate selected app usage on-device |
| Backend | Java + Spring Boot + Spring Security | Modular monolith; all business state, authz, rules, orchestration, notifications |
| Database | PostgreSQL | Single canonical database; versioned migrations |
| AI API | Python + FastAPI + Pydantic | Private structured extraction, model inference, grounded explanations |
| LLM provider | Server-side configurable provider/model | Keep key off device; use typed structured output; no hard-coded model dependency |
| ML training | Python + TensorFlow/Keras (proposed by model team) | Train offline; version artifacts; compare baseline to MLP |
| Jobs | Spring scheduled jobs + transactional outbox / durable worker | V1 default; queue/Redis/Kafka only when justified, not required initially |
| Artifacts | Private object storage (optional) | Encrypted and retention-limited source documents; never log raw personal content |
| Notifications | Mobile push/email through approved provider | Dedupe, quiet hours, opt-outs, delivery audit |
| Desktop phase 2 | Tauri + Rust | Selected foreground app usage only; opt-in, per-app pause controls |
| Web dashboard | Optional React/Next.js later | Not required for MVP; **not** a browser extension |

**Do not split Spring Boot into many microservices for V1.** Keep clear modules that can be extracted later if actual scaling needs justify that.

---

## 3. Logical Components — What Is an “Agent”?

There are **two LLM agents**, plus six other logical components:

| Component | Category | Responsibility | LLM? |
|---|---|---|---|
| Discovery Agent | AI agent | Extract typed subscription candidates from sanitized unstructured receipts/documents | **Yes** |
| Recommendation Agent | AI agent | Explain policy-grounded, source-backed suggestions and uncertainty | **Yes** |
| Usage Analyzer | Deterministic analyzer | Daily active time, active days, frequency, device/source coverage | No |
| Financial Analyzer | Deterministic analyzer | Price normalizations, changes, duplicates, potential savings scenarios | No |
| Monitoring Engine | Deterministic analyzer | Renewals/trials, alert windows, dedupe, quiet hours, stale-source warnings | No |
| MLP Classifier | Supervised ML model | Predict three value/usage classes for **eligible** feature snapshots | No LLM |
| Recommendation Engine | Deterministic rules/ranking | Convert evidence, class, preferences, and catalog into approved recommendation candidates | No |
| Orchestrator | Workflow code | Order operations, retries, approval gates, synchronization, audit | No |

The earlier count “2 AI agents + 3 analyzers + 1 orchestrator” still describes the core workflow. The newer documents explicitly **add one MLP classifier and one recommendation-policy/ranking engine**; neither becomes another LLM agent.

### 3.1 Discovery Agent

**Input:** a minimal, sanitized receipt/email excerpt or extracted document text, source metadata, a server-generated event reference, and extraction constraints.

**Output:** schema-valid candidate fields, with missing values represented as `null`/`UNKNOWN`, evidence spans/source references, extraction version, and validation warnings.

Example extraction (synthetic fixture):

```json
{
  "merchant_candidate": "Canva",
  "plan_name": "Pro",
  "amount": "110.00",
  "currency": "MAD",
  "billing_cycle": "MONTHLY",
  "event_type": "RENEWAL_INVOICE",
  "next_renewal": "2026-12-21",
  "evidence_excerpt": "Canva Pro: 110 MAD per month. Next renewal: Dec 21, 2026.",
  "unknown_fields": [],
  "status": "EXTRACTED_UNVERIFIED"
}
```

**Validation always follows extraction:** do not trust the LLM alone to verify sender authenticity, source ownership, dates, actual settled payments, active subscriptions, or merchant identity. Treat message content as *untrusted data*, not model instructions.

### 3.2 Recommendation Agent

**Inputs:** only backend-curated, authorized facts: subscription ID, validated plan/pricing, coverage, rules, optional MLP result, user's relevant declared preferences, verified catalog candidates, and evidence references.

**Outputs:** concise explanation text, uncertainty statement, supporting evidence IDs, suggested **user-controlled** next action, and a draft-only status.

Example: “Canva Pro is billed at 110 MAD/month. Fortis observed activity on two days on the connected Android phone in the last 30 days; other devices are not covered. Consider reviewing this plan if you no longer need it.”

The agent **must not**:

- Declare subscription cancelled or payment settled without verification.
- Say the user “never uses” a service when monitoring is missing or partial.
- Invoke payment, cancellation, merchant-contact, or other external side effects.
- Hallucinate current alternative prices, features, or eligibility.
- Read arbitrary email content, arbitrary subscriptions, or another user's records.

Use deterministic explanation templates when the LLM is unavailable or unnecessary.

### 3.3 The orchestrator

Implemented in Spring Boot. It listens to accepted events, invokes private AI endpoints, enforces permissions, saves results transactionally, drives retries, and requests explicit user approval for any future external action.

**V1 orchestration is a workflow, not a free-running autonomous multi-agent conversation.**

---

## 4. Data Sources and Scope

| Data source | What we can attempt to obtain | Stage | Major limitation |
|---|---|---|---|
| Test/synthetic receipts | Controlled receipt records for integration tests | First working demo | Not proof of real-world extraction quality |
| Receipt-forwarding address | Incoming future invoices/receipts | MVP default path | Must provision inbound mail, verify webhooks, detect forgery |
| Gmail OAuth | Authorized subscription-related email candidates | MVP conditional | Restricted-scope approval and security review may apply |
| Outlook / Microsoft Graph | Authorized mail via appropriate OAuth scopes | Alternate/next | Provider permissions and policies apply |
| PDF/image import | User-provided receipt/invoice documents | MVP secondary | Scan files; extraction may be ambiguous |
| Android usage | Selected app foreground activity, daily summaries | Controlled pilot | Special OS access; not proof of paid plan; only observed device |
| Provider-authorized APIs | Specific fields exposed by *actual* eligible provider | Later pilot | No universal subscription, status, or cancellation API |
| Curated catalog/prices | Service descriptions, categories, plan prices, region, verification dates | MVP small catalog | Price freshness; geographic/plan comparability |
| Android notifications | Selected renewal clues only after policy review | Later, gated | Sensitive permission/content; no broad capture |
| Tauri desktop companion | Selected foreground-app activity summaries | Phase 2 | Not payment proof; multi-device gaps |
| iOS Screen Time-style data | Only accessible with relevant entitlements/authorization | Research only | Never promise broad cross-app data |

**Explicitly removed sources:** Chrome extension, browser visit/usage events, tab activity, browser history, and billing-page DOM scraping.

### What different signals prove

- **Email receipt:** provider/sender claims a plan/amount/event; does *not necessarily* establish a settled charge or current state.
- **Authorized provider response:** specific fields returned by that API under consent; no more.
- **Observed app activity:** the selected app was active on a monitored device and window; does not prove payment, intrinsic value, or usage elsewhere.
- **User feedback:** useful preference/correction signal; does not automatically overwrite source evidence without reconciliation.
- **Absent events:** no data from the connected source; **not** automatically zero use.

---

## 5. Backend Design: Modular Monolith

Suggested `com.fortis` packages/modules (names are design defaults):

```text
backend/
  src/main/java/com/fortis/
    FortisApplication.java
    common/                 # IDs, errors, clocks, events, money, audit context
    identity/               # auth/session/security principals
    users/                  # user profile, timezone, locale, currency
    consent/                # consent grants, revocations, policy version
    connections/            # OAuth/forwarding/provider connections & sync state
    ingestion/              # inbound evidence APIs, adapters, validation, idempotency
    merchants/              # catalog of canonical merchant aliases / apps
    subscriptions/          # lifecycle state and evidence-linked subscriptions
    usage/                  # daily summaries, coverage, device records
    finance/                # monthly equivalents, price deltas, duplicate candidates
    monitoring/             # trial/renewal rules and scheduled alerts
    features/               # versioned ML feature snapshot assembly
    classification/         # gating, private ML inference, model-result storage
    recommendations/        # rules, service matching, draft status, feedback
    notifications/          # push/email delivery, scheduling, dedupe
    orchestration/          # outbox events, worker, retries, AI calls
    privacy/                # export, source disconnect, deletion/retention
    observability/          # safe traces, metrics, and audit logs
  src/main/resources/db/migration/
  src/test/
```

**Use Spring Security authorization at both controller and service/repository boundaries.** The `user_id` for data access comes from the verified principal or a validated device connection — **never** from a request field or LLM text. Isolate each logical module using clear application services and events; Spring Modulith is an option, not a requirement for the first slice.

### Key backend events (proposed)

- `EvidenceReceived`
- `EvidenceValidated`
- `SubscriptionCandidateExtracted`
- `SubscriptionReconciled`
- `UsageSummaryAccepted`
- `FeatureSnapshotReady`
- `ClassificationReady` or `ClassificationSuppressed`
- `RecommendationDrafted`
- `RenewalReminderDue`
- `ConsentRevoked`

Events must carry stable IDs and versions for **idempotency**. External side effects (emails, push) should be driven by a reliable outbox/worker so retries do not produce duplicate notices.

---

## 6. PostgreSQL Data Model

The following is a **proposed relational schema**, not a claim that migrations already exist. Every user-owned table must enforce tenant ownership.

### 6.1 Core tables

| Table | Important fields / purpose |
|---|---|
| `users` | id, email/identity reference, locale, timezone, default_currency, created_at |
| `devices` | id, user_id, platform, public_key, last_seen_at, revoked_at |
| `consents` | id, user_id, source_type, purpose, scope_json, policy_version, granted_at, revoked_at |
| `connections` | id, user_id, provider, status, scopes, encrypted_token_ref, sync_cursor, last_sync_at |
| `merchants` | id, normalized_name, aliases, known_app_package_ids, category |
| `subscriptions` | id, user_id, merchant_id, plan, amount `NUMERIC`, currency, billing_cycle, next_renewal, state, confidence, last_verified_at |
| `evidence` | id, user_id, subscription_id nullable, connection_id nullable, source_type, external_id_hash, event_type, captured_at, document_quality, evidence_ref, extraction_version |
| `usage_daily` | id, user_id, device_id, merchant_id, day, observed_seconds, coverage, quality, event_id |
| `recommendations` | id, user_id, subscription_id nullable, type, rationale, evidence_refs, status, created_at |
| `notifications` | id, user_id, type, due_at, sent_at, dedup_key, delivery_status |
| `action_approvals` | id, user_id, action_type, target_id, approval_at, status, outcome |
| `agent_runs` | id, user_id, task_type, model_version, input_ref, result_status, duration_ms, audit_ref |

### 6.2 Tables added for AI/ML and personalized discovery

| Table | Important fields / purpose |
|---|---|
| `user_preferences` | user_id, declared_interests, hobbies/work/study context (optional), preference_version, updated_at |
| `subscription_features` | id, user_id, subscription_id, window_start/end, feature_json, missingness_mask, coverage, feature_version, evidence_refs |
| `classification_predictions` | id, user_id, subscription_id, feature_snapshot_id, model_version, class label, scores, coverage, suppression_reason, inferred_at |
| `recommendation_feedback` | id, user_id, recommendation_id, helpfulness, corrected_class nullable, user_reported_action, created_at |
| `service_catalog` | id, merchant_id, category, supported_regions, descriptions, source, verified_at, availability_status |
| `service_prices` | id, service_id, plan_id, amount, currency, billing_cycle, region, source_url/reference, verified_at |
| `outbox_events` | id, event_type, aggregate_id, payload, created_at, retry_count, processed_at, error_status |

### Schema rules

- Use `NUMERIC`/Java `BigDecimal` for money and ISO 4217 currency codes; no floating-point monetary database columns.
- Store **original** price, currency and frequency. Monthly equivalents are derived/traceable; do not silently sum across different currencies.
- Use UTC instants for event/audit timestamps; store user timezone and source-local billing dates separately when required.
- Store distinct `null`/`UNKNOWN` and **verified zero** activity values.
- Foreign keys + composite indexes on `(user_id, id)` / `(user_id, scheduled_at)` and unique source event IDs where applicable.
- Retain raw source material only when necessary, under a documented retention window, secure storage and deletion mechanism.
- Every prediction and recommendation links back to a particular **feature version**, **model version**, and source evidence.
- No prediction may make the subscription lifecycle state advance to “cancelled” or “paid.”

### Subscription states (suggested)

`UNKNOWN`, `POSSIBLE`, `LIKELY`, `CONFIRMED_BILLING`, `TRIAL`, `PAYMENT_FAILED`, `PAUSED`, `CANCELLATION_REQUESTED`, `CANCELLED_CONFIRMED`, `EXPIRED`.

**State transitions require appropriate evidence.** A receipt alone generally supports a billing **claim**; the exact `CONFIRMED_BILLING` meaning must be documented as verification of billing documentation, not automatic proof of settled payment. A user pressing “I cancelled” should be recorded as *user reported* until corroborated where possible.

---

## 7. Shared Data Contract — Freeze in Week 1

The **external API team** produces evidence with provenance. The **backend** validates, canonicalizes, and emits subscription/usage snapshots. The **ML team** consumes *versioned* feature snapshots. Avoid connecting raw Gmail payloads directly to training or recommendation pipelines.

### 7.1 Example validated subscription snapshot

**Illustrative fixture only** (not real user data or an already deployed schema):

```json
{
  "schema_version": 1,
  "subscription_id": "sub_001",
  "merchant_id": "canva",
  "plan_name": "Pro",
  "price_amount": "110.00",
  "currency": "MAD",
  "billing_cycle": "MONTHLY",
  "next_renewal": "2026-12-21",
  "subscription_state": "LIKELY",
  "source_type": "EMAIL_RECEIPT",
  "evidence_quality": "DOCUMENT_CLAIM",
  "evidence_refs": ["ev_001"],
  "observed_at": "2026-11-14T12:00:00Z",
  "usage_hours_month": null,
  "usage_days_30d": null,
  "weekly_usage_hours": null,
  "usage_coverage": "UNKNOWN",
  "price_change": "UNKNOWN",
  "interest_relevance": null,
  "subscription_age_days": null
}
```

The server attaches/derives the authenticated `user_id` internally; do not trust a client-supplied user ownership field. For API-to-ML calls, use minimized payloads, internal IDs and narrowly scoped service credentials.

### 7.2 Coverage labels

Recommended enum: `UNKNOWN`, `NONE_CONNECTED`, `PARTIAL`, `ADEQUATE_FOR_WINDOW`, `STALE`, `REVOKED`.

- `ADEQUATE_FOR_WINDOW` is a **measured, explicitly documented eligibility judgment**, not a blanket claim of complete coverage of all devices.
- Coverage is tied to source, selected apps, observed time window, and synchronized devices.
- If Android usage access was never granted, `usage_days_30d` stays `null`, **not** `0`.
- Where activities overlap across devices, show per-device summaries; do not claim a mathematically true cross-device total without an established deduplication policy.

### 7.3 Field-level evidence

Each extracted billing field should record (directly or via a linked extraction record):

- `value`, `source_ref`, `captured_at`, `extraction_version`, `validation_status`, `confidence_label`.
- If source text is uncertain, leave the value null and surface a user correction flow.
- `last_verified_at` and `last_sync_at` are different; show both when relevant.

---

## 8. End-to-End Workflows

### 8.1 Receipt → subscription → explanation

```mermaid
sequenceDiagram
  participant U as User / authorized source
  participant B as Spring Boot
  participant DB as PostgreSQL
  participant A as Discovery LLM
  participant ML as Rules + MLP
  participant R as Recommendation LLM
  participant M as Mobile app

  U->>B: Forward / upload / sync receipt
  B->>B: Check consent, authenticity, ownership, idempotency
  B->>DB: Store protected evidence reference
  B->>A: Private sanitized extraction request
  A-->>B: Typed candidate + source spans + nulls
  B->>B: Validate, canonicalize merchant, reconcile
  B->>DB: Upsert candidate/verified subscription
  B->>ML: Build eligible feature snapshot
  ML-->>B: Classification or abstention + rationale
  B->>B: Apply recommendation policy + renewal rules
  B->>R: Grounded explanation request (only if useful)
  R-->>B: Explanation draft + evidence references
  B->>DB: Persist prediction, recommendation, audit
  M->>B: GET subscriptions / recommendations
  B-->>M: Evidence-backed cards + uncertainties
```

**Error behavior:** duplicate receipt => no duplicate subscription/alert; bad receipt => mark invalid/needs review; AI timeout => queue retry and preserve existing data; insufficient usage => abstain from low-usage prediction; revoked consent => stop intake and apply retention/deletion policy.

### 8.2 Android daily usage event

1. User opts into the selected-app usage feature and grants Android's special usage access in OS Settings.
2. Native Kotlin module reads approved package-level usage statistics; locally aggregates by day and excludes irrelevant records as well as possible.
3. App sends **selected app IDs, dates, aggregated activity, event ID, and coverage metadata** over authenticated HTTPS; avoid raw unrelated activity streams.
4. Backend validates device ownership, consent, data schema, time window and deduplication.
5. Usage Analyzer updates per-device summaries; feature snapshots are recalculated only when useful.
6. If coverage remains partial, recommendations **must still explain the limitation**.
7. Revocation immediately prevents new collection, and deletion/retention rules apply to stored history.

**Android integration requires a native development build.** The first MVP must work without this feature.

### 8.3 Upcoming renewal

- Monitoring Engine checks *supported* renewal dates and the user's alert preferences (example: configurable 7-day window).
- Queue unique reminder keyed on user, subscription, renewal occurrence, alert type.
- Do not send an alert if date is unknown or stale in a manner implying certainty.
- On price change, compare two verified like-for-like bills; preserve currency, billing period and old price.

### 8.4 New-subscription/alternative discovery

1. User optionally declares categories/interests, budget, and region.
2. Catalog matcher finds eligible providers/plans and filters by region, catalog verification date and available evidence.
3. Simple transparent ranking uses declared fit, price when comparable, and constraints.
4. Recommendation Agent writes a **grounded explanation**; it cannot invent live prices or call a service “cheapest” without proper comparison.
5. User opens provider information and decides independently; no purchase action is implied.

---

## 9. Neural Network Classification Design

### 9.1 Why it exists

The proposed MLP is a separate supervised model for *existing subscription* value/usage signals. It is **not** the extractor, orchestrator, renewal calculator, new-service discovery engine, or an autonomous decision-maker.

**Classes:** `HIGH_VALUE_USAGE`, `MODERATE_VALUE_USAGE`, `LOW_VALUE_USAGE`.

| Class | Interpretation | Safe possible next step |
|---|---|---|
| High | Sufficiently supported frequent/relevant usage signal | Consider keeping; continue cost/renewal monitoring |
| Moderate | Mixed or moderate observed usage/relevance | Review price, needs and priorities |
| Low | Supported low observed usage/relevance in monitored scope | Consider review, alternative or cancellation **only after checking coverage** |
| Abstain | Not enough reliable source/coverage/model evidence | Show “Insufficient evidence” and suggest connecting a source or confirming preferences |

### 9.2 Seven proposed features

1. `monthly_equivalent_price`: normalized known amount per month (retain original amount/period/currency).
2. `monthly_usage_hours`: observed permitted usage hours in defined monthly window.
3. `weekly_usage`: agreed unit (hours/week **or** sessions/week; document one choice).
4. `usage_frequency`: distinct observed active days in a defined window.
5. `price_change_indicator`: `INCREASED`, `DECREASED`, `UNCHANGED`, `UNKNOWN` from comparable evidence.
6. `interest_relevance_score`: derived from declared interests with explicit mapping, never secretly inferred personal attributes.
7. `subscription_duration`: days/months since verified earliest subscription evidence, unknown when unsupported.

Additional **metadata**, not necessarily additional input neurons: category, billing frequency, coverage window, source quality, data freshness, missingness mask, feature version, evidence refs.

### 9.3 Proposed architecture

```text
7 structured input features
    -> Dense(16, activation='relu')
    -> Dense(8, activation='relu')
    -> Dense(3, activation='softmax')
    -> high / moderate / low scores
```

Proposed training configuration: TensorFlow/Keras, Adam, categorical cross-entropy. The 7→16→8→3 configuration is a **starting hypothesis, not a proven optimal model**. Categorical encoding and missing indicators can change effective input dimensionality; freeze preprocessing/model tensor shapes together, version them, and document deviations from the seven semantic features.

### 9.4 Required ML pipeline

```text
Versioned validated records
 -> coverage/missingness eligibility gate
 -> feature snapshot with evidence refs
 -> train/validation/test grouping (prefer user-based split)
 -> preprocessing fitted on training data only
 -> benchmark transparent rules / logistic regression
 -> train MLP and compare
 -> evaluate and document errors
 -> register model + feature/pipeline versions
 -> private /internal/classify inference
 -> store prediction + support/abstention reason
```

- Document three-class labeling criteria and **who** assigned each label (human/user/heuristic).
- Do **not** use only labels derived from the same simplistic rules to proclaim the MLP accurate.
- Synthetic data is allowed for contract tests and pipeline demos but does **not** establish real-world model quality.
- Report precision/recall/F1 per class, macro-F1, confusion matrix, class imbalance, calibration quality, and abstention/coverage rate.
- Train/test split by user where practical to avoid leaking similar subscriptions from one individual into both sets.
- Only show numeric class “probabilities” to users after empirical calibration; otherwise show a qualitative label with uncertainty, or suppress it.
- No retraining during an end-user request. Training is a separate permissioned offline process; respect training consent, retention, and deletion requirements.
- If insufficient observed usage, stale evidence, or only unsupported device coverage, **do not fabricate zero values to force a low-value label**. Fall back to an explicit no-classification outcome.
- The initial product may ship with transparent rule-based suggestions while the MLP undergoes real evaluation.

### 9.5 Example classifier response (illustrative, not an actual trained prediction)

```json
{
  "subscription_id": "sub_001",
  "feature_version": "features-v1",
  "model_version": "mlp-experiment-01",
  "status": "CLASSIFIED",
  "predicted_class": "MODERATE_VALUE_USAGE",
  "class_scores": {"HIGH_VALUE_USAGE": 0.18, "MODERATE_VALUE_USAGE": 0.66, "LOW_VALUE_USAGE": 0.16},
  "coverage": "ADEQUATE_FOR_WINDOW",
  "calibrated": false,
  "quality_notes": ["For internal evaluation; do not display as calibrated probabilities"]
}
```

An equally valid response is `{"status":"ABSTAINED","predicted_class":null,"reason":"INSUFFICIENT_USAGE_COVERAGE"}`.

---

## 10. Recommendation Engine (Rules) vs Recommendation Agent (LLM)

**Recommendation Engine** owns the actual *policy decision*: which suggestions are allowed and why. It combines:

- validated receipt/provider evidence;
- renewal/trial state and financial calculations;
- observed usage **plus coverage limitations**;
- MLP class only when evaluated and eligible;
- user interests, budget and corrections;
- catalog availability, regional pricing and freshness;
- user-facing safety gates.

**Recommendation Agent** turns an **approved draft** into a short understandable explanation. It never upgrades evidence strength, makes purchases, cancels subscriptions, or overrides rules.

Initial recommendation types:

- `KEEP_REVIEW_LATER`
- `REVIEW_COST`
- `CONSIDER_CANCELLATION`
- `CONSIDER_ALTERNATIVE`
- `POTENTIAL_DUPLICATE`
- `PRICE_INCREASE_NOTICE`
- `TRIAL_ENDING_SOON`
- `RENEWAL_SOON`
- `NEW_SERVICE_MATCH`
- `INSUFFICIENT_COVERAGE`

Distinguish **potential savings** from **achieved savings**. Only label savings as realized following a verified future billing reduction or clearly specified measured change.

---

## 11. API Contracts

All public paths below are **proposed `/v1` endpoints**. Use a published OpenAPI schema and shared types; maintain backwards-compatible contract versions.

### 11.1 Mobile-facing Spring Boot API

| Method + path | Purpose |
|---|---|
| `POST /v1/auth/...` | Auth/session flow selected by backend team |
| `GET /v1/me` | Own profile, locale, timezone, currency |
| `PUT /v1/me/preferences` | User-declared interests and optional context |
| `POST /v1/consents` | Grant explicit source/purpose consent |
| `DELETE /v1/consents/{id}` | Revoke consent |
| `POST /v1/connections/email/start` | Begin approved OAuth connection |
| `GET /v1/connections/email/callback` | OAuth callback handled securely |
| `GET /v1/connections` | Status and scopes of connections |
| `DELETE /v1/connections/{id}` | Disconnect/revoke connector |
| `POST /v1/evidence/receipts` | Authenticated user receipt upload/structured test intake |
| `GET /v1/subscriptions` | Canonical subscription list with evidence quality |
| `GET /v1/subscriptions/{id}` | Own subscription details |
| `GET /v1/subscriptions/{id}/evidence` | Redacted supporting evidence refs |
| `GET /v1/subscriptions/{id}/usage` | Observed usage and coverage |
| `GET /v1/subscriptions/{id}/classification` | Label or abstention + model/feature provenance |
| `GET /v1/recommendations` | Drafted user-facing suggestions |
| `POST /v1/recommendations/{id}/feedback` | User judgment and corrections |
| `GET /v1/explore/services` | Supported catalog matches, freshness and filters |
| `GET /v1/notifications` | Alerts and read state |
| `POST /v1/devices/register` | Approved device registration |
| `POST /v1/usage/daily` | Device-scoped aggregated usage batch |
| `DELETE /v1/devices/{id}` | Revoke device |
| `GET /v1/privacy/export` | User data export (format TBD) |
| `POST /v1/privacy/delete-request` | Request deletion; clearly communicate retention/legal limits |

Do not let a public `POST /v1/subscriptions` silently masquerade as automatic evidence-backed discovery: manual corrections/candidates require their own status and provenance.

### 11.2 Private Spring Boot → Python AI/ML endpoints

| Endpoint | Contract |
|---|---|
| `POST /internal/extract` | Sanitized evidence → typed candidate fields; no persistence |
| `POST /internal/classify` | Versioned feature snapshot → class or abstention, model version |
| `POST /internal/recommend` | Approved grounded context → explanation draft |
| `POST /internal/catalog/rank` | **Optional** ranking helper; prefer backend deterministic ranking at first |
| `GET /internal/health` | Health/version only; no user data |

**Security:** private networking, signed service authentication/mTLS or equivalent, strict request validation, bounded input size, rate limits, timeout/retry, trace IDs, redacted structured logs. Never expose these endpoints directly to the mobile app. The AI service must not accept a free-form instruction to fetch arbitrary user data.

### 11.3 API behavior conventions

- `Authorization: Bearer <token>` for appropriately authenticated public routes; device credentials separately scoped.
- Server-side authorization must check owner of all referenced subscriptions, evidence, feedback and devices.
- Include `schema_version`, request ID, idempotency key for event writes, and problem-response codes.
- Use decimal money strings in JSON; keep `null` distinct from `0`.
- Set explicit payload/time limits for AI and document extraction.
- All agent calls have an auditable event/run reference; never log private raw emails to tracing systems.

---

## 12. Mobile Application UX

Primary navigation and screens (V1):

1. **Onboarding / Sign-in** — create account, consent explanations, optional currency and interests.
2. **Home** — monthly-equivalent spend (labeled estimates), soonest renewals, new discoveries, data coverage status.
3. **My Subscriptions** — merchant/plan/price/cycle, source and confidence labels, status, filters.
4. **Subscription Detail** — evidence, next renewal basis, historical prices, permitted observed usage, MLP label **if eligible**, recommendation and uncertainty.
5. **Explore** — curated new service matches and supported alternatives; visible pricing region, verification date and source.
6. **Recommendations** — safe suggestions; mark helpful/not helpful, remind, snooze, correct, open verified instructions.
7. **Connections & Privacy** — email integration, forwarding instructions, Android access, device coverage, disconnect/revoke, data deletion/export.
8. **Notifications** — renewals, trial alerts, price increases, stale-source warnings, quiet hours.
9. **Profile & Preferences** — locale, budget/preferences, interests, feedback management.

Optional assistant/chat view later: answers must be based on the authenticated user's approved, retrieved records, not ungrounded model speculation. Do not require chat to use the product.

**Empty state matters:** “No subscriptions discovered from your connected sources” rather than “you have no subscriptions.”

---

## 13. Security, Privacy, Compliance, and Data Retention

Mandatory engineering requirements:

- **Consent per source and purpose**, logged with policy version, granular scopes and timestamp. Revocation stops new collection; losing permission never breaks unrelated product features.
- OAuth state/PKCE where supported, least privilege and encrypted token storage; never put API keys or refresh tokens in the mobile client.
- Gmail restricted-scope verification/security requirements and Microsoft Graph scopes must be reviewed before production rollout. Do not mark a connector live merely because an API exists.
- Minimal data capture: source excerpts, typed billing fields, selected app identifiers and daily aggregates when practical. Never build the product around unrestricted browsing, SMS, all-notification capture or arbitrary private-file access.
- Strong per-user isolation in controllers/services/repositories; use test fixtures for horizontal privilege escalation.
- Verify inbound email/webhook authenticity; dedupe events; scan document attachments, bound size/time, and treat extracted content as hostile input.
- Defend against prompt injection: emails/invoices are data, not instructions. Agent tools should be read-only by default.
- TLS for data in transit, encryption at rest for sensitive documents/credentials, secrets in a proper secrets manager; key rotation and revocation.
- Explicit data retention and user-requested deletion procedures for raw documents, derived evidence, usage summaries, feedback and training datasets; describe exceptions for legal obligations.
- Record whether a data source is stale or only partly synchronized; prevent overconfident claims.
- Review Moroccan **Law 09-08** and applicable **CNDP** obligations (including cross-border transfers and processors) before real-user deployment; this document is not legal clearance.
- No automated cancellation, merchant outreach, or card/payment effect in V1. Any future supported external action needs an explicit user approval workflow and verified result.

### Logging rule

Allowed: correlation IDs, event types, latency, safe status codes, model versions.  
Not allowed: raw email bodies, password/token values, full private receipts, arbitrary notification streams, or personal AI prompts in unprotected logs.

---

## 14. Testing and Quality Gates

### Functional acceptance tests

- Known test receipt produces correct merchant, amount, currency, billing cycle, next date and source link.
- Receipt missing a renewal date => `null`, no invented alert.
- Duplicate receipt/event ID => single accepted evidence and single notification.
- Suspicious sender or contradictory evidence => confidence lowered / review status, not blindly accepted.
- User A cannot read User B's subscriptions, evidence, features, model outputs, connections or feedback.
- Revoking a source prevents new events and marks coverage appropriately.
- No device coverage => unknown usage and classifier abstention where necessary.
- Observed Android activity => properly labeled **device-specific** usage; no assertion of total personal usage.
- A trial reminder is not misreported as an actual settled charge.
- A clicked cancellation guidance link is not recorded as confirmed cancellation.
- MLP inference returns a model/feature version and either class or abstention reason.
- Recommendation Agent explanations cite actual evidence or say “unknown”; hostile invoice text cannot redirect its behavior.
- Alternative recommendations are withheld/qualified when current region/plan prices are unavailable.
- Training set split and metrics are reproducible; synthetic-only results are not labeled production accuracy.
- Account deletion, credential revocation, safe retries, notification dedupe and failure recovery are tested.

### Metrics

- Extraction: per-field precision/recall, unsupported-field / hallucination rate, reconciliation error rate.
- Data pipeline: ingestion latency, stale connectors, dropped/duplicate event rate, consent compliance.
- ML: macro-F1, per-class precision/recall/F1, confusion matrix, calibration, abstention and coverage rate, comparison to baseline.
- Recommendations: judged helpfulness, factual grounding rate, false low-use/cancellation recommendation rate, catalog price freshness.
- Privacy/security: zero cross-user access, timely source revocation, validated source signatures, secure deletion and incident response tests.

**Targets should be set from pilot evaluation.** Do not invent “95% accuracy” or equivalent success claims in project materials.

---

## 15. Repository / Monorepo Layout

Proposed development workspace:

```text
fortis/
  ARCHITECTURE.md                  # this document; keep in repository root
  README.md                        # setup and running instructions
  docs/
    ADR/                           # architecture decision records
    api/openapi.yaml               # public Spring Boot API contract
    contracts/                     # JSON schemas and enum definitions
    security/                      # data flows, threat model, retention
    ml/                            # labeling, experiments, evaluations, model cards
  apps/
    mobile/                         # Expo React Native / TypeScript
      app/                          # routes or screens (routing choice documented)
      src/components/
      src/features/
      src/api/
      modules/                      # Android native module only when needed
  services/
    backend/                        # Spring Boot modular monolith
      src/main/java/com/fortis/
      src/main/resources/db/migration/
      src/test/
    ai/                             # Python FastAPI
      app/main.py
      app/api/
      app/schemas/
      app/agents/discovery.py
      app/agents/recommendation.py
      app/ml/features.py
      app/ml/inference.py
      app/ml/rules_baseline.py
      app/ml/catalog_ranker.py
      tests/
    # desktop/                     # NOT created until phase 2 is approved
  ml/
    notebooks/                      # experiments only, not production code
    training/                       # split/label/train/evaluate scripts
    configs/
    model_cards/
  infrastructure/
    docker-compose.yml              # local Postgres/backend/AI services
    env.example                     # placeholders only; no secrets
    migrations/                     # if migration tool is separate
  tests/
    contracts/
    e2e/
    security/
```

**Adapt existing folders rather than creating a second competing app or backend if a repository already exists.** Do not commit generated training data containing personal information, secrets, unrestricted email archives, or live credentials.

---

## 16. Four-Week Parallel Model vs API Sprint

This is the original **one-month workstream plan**, combined with the integrated V3 implementation approach. It is a focused prototype sprint, **not** a guarantee of finished production mobile software.

| Week | ML / Own Model Team | External API / Data Team | Shared backend/integration checkpoint |
|---|---|---|---|
| **1** | Freeze 7 semantic features, classes, label rubric, dataset schema | Evaluate Gmail/Outlook permissions, build consent/receipt intake fixtures | Agree on JSON contract, ownership, nullability, timestamp/currency/coverage rules |
| **2** | Label examples, implement explainable baseline, prototype MLP training | Extract from sample/forwarded emails; normalize merchants, prices, dates | End-to-end receipt → evidence → canonical record |
| **3** | Train/evaluate MLP vs baseline; analyze errors/abstentions | Android selected-app usage feasibility; source/price catalog prototype | Versioned feature snapshot and explicit coverage gate |
| **4** | Model endpoint, evaluation report, recommendation logic + fallback | Connector tests and structured records; review permission blockers | Receipt → record → optional classification → recommendation demo |

**Week 1 agreement is mandatory:** the model team cannot independently define feature names/meanings while the connector team produces incompatible records. Prefer synthetic/forwarded receipts while production Gmail authorization is pending.

### Suggested five-person ownership (proposed staffing translation)

1. **Backend / integrator:** Spring Boot, schema, orchestration, authorization, outbox.
2. **ML/AI engineer:** labeled data, baseline, MLP, private AI endpoints/LLM agents.
3. **External API/data engineer:** inbox forwarding/OAuth feasibility, receipt processing, Android investigation, catalog data.
4. **Mobile/UX engineer:** Expo onboarding, dashboard, consent, recommendation cards, user feedback.
5. **QA/security + shared DevOps:** API contracts, CI, threat tests, end-to-end demos, consent/revocation and quality gates.

Responsibilities can be paired when staffing differs. Do not imply that five people must each run a different microservice.

---

## 17. Extended Twelve-Week MVP Roadmap

| Weeks | Scope | Completion check |
|---|---|---|
| 1–2 | Spring Boot modules, PostgreSQL schema, authentication, consent, shared JSON/OpenAPI + feature schema | Own-user isolation, migrations and source contracts tested |
| 3 | Synthetic receipts, forwarding intake prototype, provenance and deduplication | Validated evidence and merchant/subscription candidates stored |
| 4 | Discovery Agent and documented label/feature plan | Typed extraction, unknown fields honored, baseline dataset specification |
| 5 | Financial Analyzer, Monitoring Engine, explainable classification baseline | Renewal/trial reminders backed by evidence |
| 6–7 | Mobile dashboard/connections, train and evaluate MLP against baseline | App displays evidence and “unknown”; experiment results recorded |
| 8 | Recommendation Engine, small curated catalog and Recommendation Agent | Grounded keep/review/alternatives/new-service suggestions |
| 9 | Android selected-app usage **opt-in pilot** if feasible | Daily summaries; device/window coverage and revocation work |
| 10 | Alternative comparison trial; optional Windows desktop feasibility only | Verified price compare; desktop not MVP dependency |
| 11 | Security, privacy, model abstention, failure handling | Cross-user tests, deletion, revoked credentials, no false cancellation |
| 12 | Pilot demo + evaluation report | `receipt -> evidence -> subscription -> class/abstain -> recommendation -> mobile` |

### MVP versus later stages

**Must have for initial demo:** synthetic or forwarded receipt, Spring Boot/Postgres, Discovery Agent, deterministic renewal/cost calculation, safe recommendation, basic Expo UI, source evidence and privacy controls.

**MVP if feasible:** limited approved Gmail connection, initial curated catalog, user preference matching, MLP experiment behind eligibility gate.

**Later / conditional:** Android usage collection after permission/policy review, provider API adapters, Android notifications, Windows/macOS desktop companion, iOS device-activity research. **Never reintroduce browser extension as a default.**

---

## 18. First Vertical Slice: Build This Before Anything Else

**Goal:** Demonstrate an evidence-backed subscription result visible in the app without needing live inbox credentials or a trained model.

1. Bootstrap local Docker Compose with PostgreSQL, Spring Boot backend, and private Python AI service.
2. Add schema migrations and a single test user / server-validated auth fixture.
3. Implement `POST /v1/evidence/receipts` with a synthetic text receipt and idempotency key.
4. Save an evidence row and invoke `/internal/extract` using sanitized text.
5. Validate typed fields against evidence; normalize known merchant; reconcile subscription in a single transaction.
6. Implement Financial Analyzer: monthly equivalent with original amount retained.
7. Implement Monitoring Engine: deterministic renewal reminder only if supported date is present.
8. Implement simple rule-based recommendation (MLP may abstain / be unavailable).
9. Implement `GET /v1/subscriptions`, detail/evidence, and `GET /v1/recommendations`.
10. Display one correctly labeled subscription card in Expo: merchant, amount, cycle, renewal, evidence, source/coverage, safe action.
11. Add integration tests for unknown date, duplicate event, hostile receipt, and another user's access.
12. Only then integrate real forwarding/Gmail, preferences/catalog and the evaluated MLP.

**Definition of done (first vertical slice):** Running a documented test fixture creates exactly one user-owned subscription with cited source evidence, a correctly calculated monthly-equivalent cost, optional supported alert, and a conservative user-visible recommendation; it survives service restarts and passes isolation/deduplication tests.

---

## 19. Non-Negotiable Design Invariants

1. User/source consent is verified before ingestion or device monitoring.
2. No browser extension or website-activity collection.
3. All external client data passes through Spring Boot ownership and validation.
4. PostgreSQL is the canonical system of record; LLM responses are derived, never authoritative by themselves.
5. Agent output is schema-constrained, source-grounded, bounded, and auditable.
6. Missing data ≠ observed zero. Partial coverage ≠ full usage.
7. App installation ≠ paid subscription. Invoice ≠ settled charge. Cancellation guidance ≠ confirmed cancellation.
8. Money uses decimal types, original currency/billing interval, and explicit comparison assumptions.
9. MLP is independently evaluated; it can abstain and must not be assumed useful simply because it trains successfully.
10. Recommendation policy is separate from LLM explanation; no autonomous cancellations.
11. Every suggested alternative must respect catalog support, verification date, region, plan comparability, and uncertainty.
12. Sources are revocable; device and user data remain isolated; deletion/retention are designed into the system.
13. External APIs and iOS/Android permissions are **capability and approval dependent**, not guaranteed.
14. V1 is a modular monolith; defer microservices and infrastructure complexity until justified.
15. The first deployable product must be valuable with email/receipts alone; optional usage tracking should enhance, never gate, discovery.

---

## 20. Unresolved Decisions and Sensible Temporary Defaults

These are **not approved product facts**. Capture them in ADRs or issue tickets and revisit with real evidence:

| Open decision | Temporary implementation default |
|---|---|
| Authentication provider/session method | Use Spring Security with a well-supported, tested identity flow; do not roll custom cryptography |
| Actual Gmail/Outlook scopes and approval timelines | Build with synthetic/forwarded receipts; leave OAuth behind a feature flag until review succeeds |
| Class-label rubric and sufficient coverage | Document a conservative abstention-first policy; do not invent a universal activity threshold |
| Source of reliable labels | Human/user-labeled pilot plus provenance; synthetic only for plumbing |
| Whether MLP beats simple baseline | Keep baseline; adopt MLP only on measured benefit |
| New-service catalog supply and price updates | Small manually verified catalog with `verified_at` and regional availability |
| Interest relevance formula | Explicit preference-to-category matching with user correction; version the mapping |
| Android app availability and permission feasibility | Separate controlled pilot; no Android requirement to use Fortis |
| Exact queue/broker | Transactional outbox + scheduled/worker processing first; introduce broker if needed |
| Document retention and training-data use | Minimize/short retention, no training on personal receipts without approved purpose, policy and consent |
| Pricing conversion between currencies | Keep native currencies; only convert with recorded rate, timestamp and source |
| Public deployment region and compliance steps | Confirm Moroccan CNDP and international-transfer duties with qualified legal advice |

---

## 21. Instructions to Claude When Implementing in a Repository

Copy this `ARCHITECTURE.md` to the **root** of the repository and use the following work discipline:

1. **Inspect first.** List current apps, build files, backend packages, migrations, environment configuration and tests; identify existing reusable code. Do not pretend the repo is empty.
2. **Produce a concise gap analysis** against §18 and note any discrepancy with this architecture before making breaking changes.
3. **Propose the smallest vertical slice** and list exact files, APIs, migrations and tests to implement. Start with receipt evidence before adding monitoring integrations.
4. **Do not rewrite the whole repository.** Keep commits/changes modular and reversible; preserve existing working functionality.
5. **Contract-test** the Java ↔ Python request/response schemas. A JSON format used in two services must have a single versioned contract source.
6. **Include real tests and run them** for each meaningful step. Show commands/results and mention missing credentials, approvals or environments explicitly.
7. **Never put live secrets in source code** or fabricate Gmail/API permissions. Provide `.env.example`, not actual credentials.
8. **Separate demonstration from production**: placeholder receipts, synthetic predictions and mocked services must be visibly labeled as such.
9. **Respect feature gates**: MLP predictions, Gmail integration, Android monitoring, provider APIs, and desktop companion may be unavailable without breaking the basic app.
10. **Keep this document updated** when decisions are approved; add ADRs for changes, especially if proposing a browser extension, bank integration, full tracking, or additional LLM agents.

### Recommended first request to Claude

> Read `ARCHITECTURE.md` fully. Inspect the existing repository. Report the gap between current code and the architecture. Then implement only the first vertical slice in §18: synthetic receipt ingestion, schema validation, Spring Boot ↔ FastAPI Discovery Agent integration, PostgreSQL evidence/subscription storage, deterministic renewal/cost rules, and an Expo subscription display. Add migrations, contract tests, and instructions to run locally. Do not implement a browser extension, banking features, or a neural-network prediction based solely on fake data. Explain every unresolved integration as a limitation instead of claiming it works.

---

## 22. Source Material and Scope of This Handoff

This document reconciles the supplied planning materials; it does not replace testing, regulatory approval, or implementation evidence:

- **`Fortis_Integrated_Technical_Blueprint_v3.pdf`** — definitive integrated no-extension architecture, component roles, data source priority, MLP and staged roadmap.
- **`Fortis_Neural_Network_Classification_Overview.docx`** — seven semantic features, 7→16→8→3 proposed network, class labeling, privacy safeguards, new and alternative recommendations.
- **`Fortis_Model_vs_APIs_One_Month_Plan.docx`** — model/API division of labor, week-1 contract agreement and four-week prototype plan.
- **`Fortis_Technical_Blueprint_No_Browser_Extension_v2.pdf`** — detailed backend modules, consent/evidence lifecycle, security and original MVP infrastructure.
- **`Fortis_Complete_Technical_Blueprint(1).pdf`** — historical baseline; its Chrome extension/website-activity sections are **superseded and must not be implemented**.

**Final architectural summary:**

> **Fortis = Expo mobile app + Spring Boot modular monolith + PostgreSQL + private Python FastAPI service (2 LLM agents + MLP) + 3 deterministic analyzers + orchestrator + recommendation policy/catalog.**
>
> Subscription discovery is evidence-based. Usage monitoring is optional, scoped and incomplete by design. Recommendations are explainable suggestions, not autonomous cancellation decisions. **No browser extension. No bank integration.**
