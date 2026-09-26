# Fortis — architecture only

Reference: [Document of archecture.png](../../Document%20of%20archecture.png).

This document maps the supplied diagram to folders. **There is no new application or backend code, no installed dependencies and no running infrastructure from this setup.** Folder existence does not mean a component is implemented.

## Applications

| Folder | Responsibility |
| --- | --- |
| `apps/website` | Public marketing website; existing static files in `apps/website/dist/` |
| `apps/customer-web` | Customer web banking |
| `apps/mobile` | Customer mobile banking, React Native |
| `apps/admin` | Administration portal |
| `apps/fraud-analyst` | Human fraud investigation and review |
| `apps/support` | Customer support portal |
| `apps/operations` | Operations portal |

The diagram names Next.js for the marketing website and React Native for mobile. Other framework and vendor choices remain undecided. The current website is static HTML/CSS/JavaScript; it has only been relocated into `apps/website/dist/`, without a framework migration.

## Backend boundaries

| Folder under `services/` | Responsibility |
| --- | --- |
| `api-gateway` | API entry boundary: authenticated routing, request context and access-policy enforcement |
| `identity` | Sessions, MFA, device trust and identity authorization |
| `customer` | Profiles and consent |
| `account` | Account lifecycle and freeze state; balances are ledger projections |
| `beneficiary` | Payee lifecycle and trust |
| `transaction` | Idempotent transaction orchestration and outbox |
| `ledger` | Exclusive owner of immutable double-entry journal |
| `card` | Card lifecycle, controls and authorization |
| `payment` | Payment rails, clearing and settlement |
| `limits` | Daily and per-transaction limits |
| `kyc-compliance` | Only caller of identity, document, AML, sanctions and PEP providers |
| `notification` | Push, SMS and email delivery |
| `audit` | Append-only audit ingestion and WORM export |
| `fraud-risk` | Deterministic risk policy, validators and human review |
| `decision-history` | Immutable, versioned risk decisions and override evidence |
| `fraud-agent` | Advisory AI with scoped read-only evidence and no banking credentials |
| `event-relay` | Transactional outbox CDC/relay; at-least-once delivery |
| `analytics` | Kafka-fed reporting; never queries banking databases |

The fraud agent, decision history, event relay and analytics folders represent logical boundaries in the diagram. Separate folders do not predetermine that each must become its own deployed process; settle deployment granularity before implementation.

## Shared packages

`packages/contracts`, `design-tokens`, `ui`, `api-client` and `service-runtime` reserve places for shared contracts, brand values, interface components, API clients and infrastructure utilities. They must not introduce shared domain state or cross-service database access.

## Infrastructure boundaries

`infra/edge`, `data`, `events`, `object-storage`, `observability` and `deployment` contain requirements only. No provider, database instance, message broker or cloud resource is provisioned.

## Required system rules

1. **Ledger is authoritative.** Only ledger writes immutable double-entry journal entries. Corrections use reversals; balances derive from journal entries, never cache.
2. **Database per service.** Each service owns its data; other domains use authorized APIs or events.
3. **Durable idempotency and concurrency control.** Redis may accelerate checks but cannot establish financial truth.
4. **Committed events only.** Domain changes and outbox records commit together inside the owning database. Consumers deduplicate and support bounded retries and controlled replay.
5. **AI is advisory.** Read-only scoped evidence, no banking credentials or write tools. Validate schema, confidence and evidence references; fall back to deterministic policy or human review.
6. **Human actions are auditable.** Overrides, freezes and policy changes require immutable records and versioned decisions.
7. **KYC owns provider integrations.** Identity/document checks, AML, sanctions and PEP screening enter through the compliance boundary.
8. **Authorization and settlement differ.** Card authorization does not itself settle money; clearing and settlement have separate flows.
9. **Analytics is asynchronous.** Reports use the warehouse/lake, not direct queries against live banking databases.
10. **Security surrounds every boundary.** Authentication, authorization, device trust, scoped permissions, network isolation, secrets management and observability must be designed before live financial operations.

## Read the supporting architecture documents

- [Diagram coverage](COVERAGE.md) maps each major PNG block to an existing folder.
- [Flows and ownership](FLOWS.md) explains how the boundaries interact.
- [External integrations](INTEGRATIONS.md) records which domain owns each provider relationship.
- [Decisions to settle](DECISIONS.md) separates requirements from unresolved choices.
- [Future implementation order](ROADMAP.md) defines dependencies and completion conditions.
- [Architecture review](REVIEW.md) records this review and its limits.
