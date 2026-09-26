# Flows and ownership

This is a logical interpretation of the supplied PNG, with unresolved implementation decisions called out explicitly. It does not select a backend framework or create executable workflows.

## Entry and trust boundaries

The marketing website serves public content. Customer web/mobile and the four staff portals reach banking capabilities through the edge/API boundary. They never receive database credentials or call internal database tables.

Identity owns sessions, MFA and device/identity trust. Gateway applies entry policies and routes authenticated calls; each domain still checks permissions and business rules. Customer identity and staff permissions must not be interchangeable. Propagate request ID, trace ID and correlation ID through calls and committed events without treating caller-supplied IDs as proof of identity.

## Onboarding and compliance

Customer owns profile and consent. KYC/compliance alone contacts the verification/screening providers and owns the resulting compliance decision and artifact references. Inconclusive checks and hits go to authorized manual review. Account owns account restrictions and lifecycle state; it must not become unrestricted solely because a browser or provider callback claims onboarding is complete.

The diagram does not assign manual compliance review to a specific one of the four staff portals. That UI placement remains open; it is not silently assigned to fraud analysts or support.

## Financial command and ledger commit

| Owner | Authority | Must not do |
| --- | --- | --- |
| Transaction | Durable command identity, orchestration, workflow status and recovery | Write ledger tables or treat a timed-out posting as definitely failed |
| Account | Account lifecycle/restrictions and displayed projections | Establish spendable funds from a stale projection |
| Beneficiary | Payee identity, age and trust state | Approve money movement on its own |
| Limits | Limit policy and the agreed reservation/consumption model | Allow concurrent requests to bypass caps through independent check-only decisions |
| Fraud/risk | Versioned policy decision and review requirements | Write balances or journal entries |
| Ledger | Authoritative postings and balance derivation | Accept unbalanced/unauthorized entries or use cache as financial truth |

The target flow checks durable idempotency, identity, account restrictions, payee and limits, then obtains a bounded fraud-policy decision before the ledger operation. Ledger must enforce balanced debits/credits per currency, immutable entries and corrections by reversal.

Each owning database has its own transaction. Ledger postings and ledger outbox facts must commit atomically in the ledger database. Transaction-workflow state and its outbox belong to the transaction database. A relay or Kafka publish cannot make two independent database commits atomic.

The mapping between a ledger commit and the diagram's `transaction.completed` event remains to be specified. Document the producer and exact meaning before implementation: a completion event must not promise financial settlement before the authoritative commit is known. Recovery must use the same operation identity after a timeout to avoid duplicate posting.

Reservation semantics, available-balance checks, isolation level, freeze races, limit concurrency and recovery state transitions are open decisions, not solved by this folder setup.

## Fraud, advisory AI and human review

The PNG's pipeline comprises feature extraction, deterministic rules, behavioral risk, risk scoring, optional AI investigation, AI-output validation, evidence validation, policy decision and human review.

Signals include amount/velocity, customer history, beneficiary age, device trust/age, IP/location, login and failed-auth events, behavior and previous cases. `fraud-risk` owns the pipeline and policy. `fraud-agent` receives only scoped read-only evidence and may summarize/explain/recommend; it cannot execute transfers, change balances, create journal entries, delete audit history or bypass permissions/limits.

Validate output shape, allowed recommendation, confidence and the existence of every evidence reference. Policy yields ALLOW, STEP-UP, HOLD or BLOCK. AI outage, timeout, malformed output, low confidence or invalid evidence triggers deterministic policy, further verification or human review—not automatic approval. Deterministic banking/risk controls must operate when AI is offline.

Authorized analysts can review, reject, hold, request verification, mark false positives/confirmed fraud and request an account freeze. Account service remains the owner of the freeze mutation. Record human decisions and reasons in decision history and immutable audit.

Decision history captures decision/transaction IDs, risk score, rules triggered, AI recommendation/confidence, evidence IDs, model/prompt/policy versions, human decision, override reason and final decision. Offline research/model review uses controlled analytical data and has no production write access.

## Card authorization versus settlement

Card owns lifecycle and controls: requesting/approving issuance, manufacturing/shipping/delivery, activation, freeze/block/replacement/cancellation, spending controls and authorization decisions. The exact transition and hold model must be specified before implementation.

Payment owns payment rails and clearing/settlement intake. Clearing is distinct from real-time authorization; approving an authorization is not a settled journal posting. Only ledger writes the resulting financial records through authorized commands. Provider message deduplication, holds, reversals and reconciliation need agreed contracts across these owners.

## Events, audit and analytics

The PNG lists transaction created/completed/failed, account frozen, card authorized/declined, fraud alert/case, notification requested, audit and security login events. `packages/contracts` will define versioned payloads and the producer for each event; `infra/events` defines transport requirements. Topic names alone are not complete contracts.

Outbox/CDC publishes committed facts at least once. Consumers deduplicate by event ID and consumer, retry with bounded exponential backoff and isolate repeated failures in per-topic DLQs. Replay requires operational permission and audit. Ordering/partition keys, retention, retry counts and compatibility rules remain undecided.

Notifications, audit, fraud, card/account projections and analytics are event consumers. Analytics reads the asynchronous warehouse/lake, never live banking tables. Financial authorization must not depend on an untrusted or duplicated event independently causing a posting.
