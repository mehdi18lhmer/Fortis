# External integration ownership

The diagram identifies integration categories; it does not provide selected vendors, accounts, credentials or final protocols. These relationships remain architecture requirements.

| External boundary | Owning domain | Required separation |
| --- | --- | --- |
| Identity and document verification | KYC/compliance | Results and artifacts are persisted/referenced and audited; no calls directly from unrelated services |
| AML, sanctions and PEP screening | KYC/compliance | Inconclusive/hit results escalate to authorized manual compliance review |
| Card issuer/processor | Card for lifecycle/authorization; payment for clearing/settlement intake | Define separate contracts and ownership for each message type; ledger alone writes financial entries |
| Visa/Mastercard and merchant/ATM messages | Card authorization or payment clearing path, according to message type | Direct network access versus processor-mediated access is not decided |
| Card manufacturing and shipping | Card | Delivery/shipping status cannot silently activate a card or bypass lifecycle validation |
| External payment rails | Payment | Provider acknowledgment, final settlement and reconciliation must have distinct meanings |

Authentication/signature verification of callbacks, duplicate/out-of-order messages, deadlines, retry rules, sandbox environments, failure recovery and audit must be specified for each adapter before implementation. These are design questions, not configured controls.

Customer/staff identity, push/SMS/email delivery and AI model providers will also require choices for their owning domains. The PNG does not name those vendors. No external integration belongs in the public website, a shared UI package, or a directly exposed database connection.

See [open decisions](DECISIONS.md) and [flows](FLOWS.md).
