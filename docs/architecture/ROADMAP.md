# Future implementation order

**No implementation is part of the current architecture-only setup.** This sequence records dependencies; it does not authorize coding.

| Stage | Work to agree and later implement | Completion evidence required |
| --- | --- | --- |
| 1. Architecture decisions | Deployment granularity, frameworks/providers, access model and the relevant open decisions | Reviewed boundaries and explicit decisions; no hidden defaults |
| 2. Secure foundation | Identity, gateway, service authorization, audit contract, request tracing and verification pipeline | Denied-access and identity-boundary checks; usable audit/trace evidence |
| 3. Onboarding | Customer consent, KYC/manual review and account restrictions | Review/escalation and lifecycle behavior verified |
| 4. Financial foundation | Ledger, reservations, limit concurrency, durable idempotency and owner-local outbox | Persistent double-entry, duplicate, concurrency and recovery tests |
| 5. First transfer slice | Beneficiary checks, deterministic fraud policy, orchestration, ledger commit, audit and recovery | Timeout-after-commit, retry, freeze/limit races and no-double-posting evidence |
| 6. Events and customer journeys | Typed consumers, notifications, DLQs/replay and authenticated web/mobile integration | Contract/replay tests and authorized end-to-end journeys |
| 7. Cards and external payments | Issuance, controls, authorization, clearing/settlement and reconciliation | Provider-sandbox and duplicate/out-of-order message verification |
| 8. Human review and optional AI | Staff review, immutable decisions, scoped AI evidence, validators and fallback | Permission/override tests and continued operation without AI |
| 9. Operations and deployment | Support/operations journeys, analytics, HA, secrets, retention, SLOs and recovery/release drills | Measured operational requirements and tested restore/rollback procedures |

Security, audit and observability begin with the foundation and continue throughout. They are not deferred until the last stage. The first transfer needs a minimal reliable audit/outbox path before later event-platform expansion.

Each service or folder is a logical ownership boundary. Its existence does not establish implementation, deployed isolation or tested financial behavior.
