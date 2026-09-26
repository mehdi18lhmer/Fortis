# Coverage of the supplied diagram

Review scope: the local `Document of archecture.png` and the documentation-only folder structure. The mappings below preserve the logical boundaries in that reference; they are not a new deployment plan.

| Major block in the PNG | Folder/document mapping | Details accounted for |
| --- | --- | --- |
| Channels | `apps/website`, `customer-web`, `mobile`, `admin`, `fraud-analyst`, `support`, `operations` | All seven entrypoints; customer and staff access remain distinct |
| Edge and security boundary | `infra/edge`, `services/api-gateway`, `services/identity` | DNS, CDN, WAF, ingress, authentication, device trust, secrets, mTLS and network policies |
| Core banking domains | `services/identity`, `customer`, `account`, `beneficiary`, `transaction`, `ledger`, `card`, `payment`, `limits`, `kyc-compliance`, `notification`, `audit` | Explicit owners for the domain responsibilities shown |
| Authoritative ledger | `services/ledger`, `infra/data`, [flows](FLOWS.md) | Immutable journal, balanced postings, reversals, authoritative balances |
| Fraud/risk pipeline | `services/fraud-risk`, `services/fraud-agent`, `apps/fraud-analyst` | Feature extraction, rules, behavior, scoring, AI/evidence validation, policy, human review and fallback |
| Decision history and offline model review | `services/decision-history`, `services/audit`, `services/analytics` | Versioned decision evidence, overrides, WORM audit and offline research without production writes |
| Event platform | `infra/events`, `services/event-relay`, `packages/contracts` | Kafka topology, topics, schema registry, owner-local outbox, consumer deduplication, retries and DLQs |
| Data layer | `infra/data`, each owning service | Separate service databases, PostgreSQL HA/PITR, non-authoritative Redis |
| Documents and object storage | `infra/object-storage`, `services/kyc-compliance`, `services/audit` | KYC artifacts, statements/reports, encryption, versioning, signed URLs and retention |
| Warehouse and analytics pipeline | `services/analytics`, `infra/data`, `infra/events` | Asynchronous ETL/sinks into the warehouse/lake; no reporting against banking databases |
| External card infrastructure | `services/card`, `services/payment`, [integrations](INTEGRATIONS.md) | Issuer/processor, networks, manufacturing/shipping, merchant/ATM authorization, separate settlement |
| Compliance integrations | `services/kyc-compliance`, [integrations](INTEGRATIONS.md) | Identity/document verification, AML, sanctions, PEP and manual escalation |
| Observability and SRE | `infra/observability` | Request/trace/correlation context, metrics/logs/traces, on-call, SLOs and error budgets |
| CI/CD and infrastructure as code | `infra/deployment`, `tests`, `scripts` | Reviewed changes, verification and future controlled delivery; no configuration installed |

## Structure decisions introduced by this repository

The shared-package folders and the exact names of logical service folders are organizational choices. The PNG does not require a separate deployable process for every folder. No additional banking products or business services have been invented to populate the tree.

The complete existing website lives in `apps/website/dist/`, with original supplied images in `apps/website/reference-images/`. There is one editable copy. The hosting configuration points to this location; migration to a new framework remains a separate decision.

This confirms coverage of the diagram's major blocks. It does not establish that API contracts, schemas, provider behavior or operational controls have been implemented or proven.
