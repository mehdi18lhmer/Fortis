# Decisions to settle before implementation

## Existing website

The user requested that the complete existing website be placed inside `apps/website`. Static files now live in `apps/website/dist/`; original supplied images live in `apps/website/reference-images/`. `.openai/hosting.json` stays at the repository root and points to the relocated site. File contents and design are unchanged. A future Next.js migration needs its own agreed scope.

## Frameworks and deployment granularity

Next.js for marketing and React Native for mobile are named in the diagram. Backend language/framework, web-portal framework, package manager, mobile tooling and CI/CD implementation are not selected. Logical domains need separate ownership; whether every boundary is independently deployed remains a design decision.

## Transaction consistency

The diagram calls for database-per-service and an orchestrated transaction with a ledger commit. One ordinary SQL transaction cannot cover two independently owned databases.

Before implementing transfers, specify durable orchestration, a stable idempotency key, the ledger's owner-local atomic commit, timeout recovery, duplicate prevention and reconciliation. A timeout after submitting a posting means the result may be unknown; retry/query the same operation rather than create another posting. Decide reservations, isolation levels and available-balance rules explicitly.

## Outbox ownership

Outbox entries and domain facts commit together in the owner's database. A centralized relay must not receive unrestricted access to every domain. Choose owner-managed relays or scoped CDC publications and credentials.

## External providers

Choose customer/staff identity providers, KYC vendors, payment rails, issuer/processor, cloud/regions, object storage, retention policy, key management, analytics storage, model provider, production domains and app-signing accounts later. None are configured now.

## Production requirements

The diagram specifies Kafka across availability zones with three brokers, replication 3 and minimum ISR 2; HA databases with recovery; Redis replicas/Sentinel; encrypted object storage; WORM audit; private networking and mTLS; managed secrets; golden-signal monitoring and SLOs. These are requirements, not claims about installed infrastructure.

## Access, contracts and operational details

Before the relevant implementation slice, resolve:

- Customer/staff identity audiences, role/permission matrix, session/device trust and manual compliance-review portal placement.
- Service API contracts and versions; authoritative producers and meanings of events, especially financial completion.
- Card/limit reservations, concurrent debits, account-freeze races and available-balance checks.
- Provider-mediated versus direct network integrations, callback authenticity, deduplication and reconciliation.
- Timeout/retry budgets, partition/ordering keys, DLQ replay permissions and schema compatibility.
- Data classification, redaction, retention, encryption-key ownership, backup recovery objectives and restoration tests.
- SLO targets, alert thresholds and on-call/release responsibilities.

These open items do not block documenting the folder structure. They do block calling the system implementation-ready or production-ready.
