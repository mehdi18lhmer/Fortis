> **Superseded on 2026-11-14** by the root [`ARCHITECTURE.md`](../../ARCHITECTURE.md) (subscription intelligence, not a bank). Kept for history only — do not build from this file. Code comments that cite "ARCHITECTURE.md §N" in `ai/` and `backend/` refer to the sections of this archived version.

# Fortis — System Architecture

**AI-Native • Secure • Scalable • Modular • BOA-Integrated**
*Modern banking. Powered by AI.*

| | |
|---|---|
| **Author** | Elmahdi |
| **Date** | 2026-10-03 |
| **Project type** | Digital-native neobank concept powered by Bank of Africa (BMCE Group) |
| **Status** | Architecture and product specification — source of truth for this repo |
| **Goal** | A serious, production-style Fortis prototype with a BOA-backed architecture, including an **Admin Operations AI Agent** |

Diagram: [`docs/system-architecture.png`](docs/system-architecture.png)

> **This file is the single source of truth.** Read it before any work in this repo. If code and this document disagree, this document wins — or update this document first, on purpose.

---

## 1. Project overview

### 1.1 What Fortis is

Fortis is a **mobile-first neobank experience**: a separate digital banking brand for **Bank of Africa (BOA)**. It is **not** a replacement for the main BOA banking app.

Target customers:
- young customers
- first-job professionals
- mobile-first users
- customers who want a simpler banking experience

Strategic role: similar to what **Simple** is for Attijariwafa, with its own architecture, branding, and user experience.

### 1.2 Positioning

> **A digital-native banking brand powered by Bank of Africa.**

**BOA owns the bank. Fortis owns the experience.**

| BOA is responsible for | Fortis is responsible for |
|---|---|
| Banking licence | Mobile app |
| Core banking | Customer experience |
| Ledger / system of record | Onboarding UX |
| Accounts | Cards UX |
| Payment rails | Transfers UX |
| Compliance | Notifications |
| KYC / AML | Customer support experience |
| Fraud systems | Admin tooling |
| Settlement | AI layer |
| | Transaction enrichment |
| | Analytics |
| | Operational orchestration |

---

## 2. Product scope

### 2.1 Surfaces

- **Mobile App** (iOS / Android)
- **Web App** (optional customer access)
- **AI Assistant** (customer-facing, in app)
- **Notifications**
- **Admin Portal** (operations)
- **Developer / Partner Portal** (optional, future)

### 2.2 Mobile app — first release (from the UI/UX design, 2026-11)

The mobile app's first release follows the **"Fortis App — UI UX"** design (11 screens): a **subscription tracker**. Fortis finds subscriptions from receipts the customer shares (forwarded emails, Gmail read-only, uploads, pasted text), reminds them before renewals, and suggests what to review based on app usage. It powers §8.5's "subscription detection" as a standalone product.

**Tabs — exactly 4, plus a centre "Add receipt" button:**

1. **Home**: monthly spend, the subscription to review, upcoming renewals
2. **Subs**: every subscription, with search and filters
3. **Insights**: spend split, usage, monthly trend, AI suggestions
4. **Profile**: data sources and privacy controls (pause, export, delete)

Other screens: onboarding (3), connect sources, subscription detail, add receipt, alerts, and choose-plan.

The receipt AI **proposes**; the customer **confirms** before anything is saved (rule §15.6). The banking tabs (Cards, Pay) and the banking MVP below are **deferred**, not dropped. See §14 item 6.

### 2.3 MVP features

**In MVP:**
- onboarding
- phone verification
- CIN verification
- selfie + liveness
- e-signature
- account creation orchestration
- virtual card
- physical card order flow
- balance view
- transactions
- transfers
- bill payments
- mobile top-up
- card controls
- notifications
- security settings
- multilingual support (Arabic, French, English)
- Arabic RTL
- support
- AI-powered insights
- Admin AI Agent for operations

**Later (do not build in MVP):**
- savings
- MRE remittance features
- advanced budgeting
- payment links
- merchant QR payments
- family accounts
- lending / BNPL
- investment products

---

## 3. Architecture summary

Fortis is a **layered, modular, AI-native system** with 10 layers:

1. Client Layer — §4
2. Edge Layer — §5
3. Core Platform Services — §6
4. Event Bus — §7
5. AI Platform Layer — §8
6. Banking Provider Abstraction Layer — §9
7. Data Layer — §10
8. Cross-Cutting Concerns — §11
9. External Services — §12
10. Bank of Africa Integration — §13

```
 Clients (Mobile · Web · Admin · Dev Portal · AI Assistant · Notifications)
                              │
                         Edge Layer
                              │
                   Core Platform Services ◄──► External Services
                              │
                     Event Bus (Kafka)
                              │
                AI Platform (AI-Native Layer)
                              │
             Banking Provider Abstraction Layer ◄──► Bank of Africa
                              │
                          Data Layer

 Cross-cutting (all layers): Security · Observability · CI/CD · Compliance & Audit
```

The Admin Portal has a direct path to the **Admin Operations AI Agent** (dashed purple line in the diagram). The agent reads from the Card, Risk & Fraud, Support, and Audit services through the AI Tool Gateway.

---

## 4. Client layer

*Multi-platform experience for customers and operators.*

| Client | Stack | Purpose |
|---|---|---|
| **Mobile App** (iOS / Android) | React Native + Expo + TypeScript | Customer banking: onboarding, auth, balance, transactions, cards, payments, profile, AI assistant, notifications, support |
| **Web App** (customer) | Next.js + TypeScript | Public marketing site at `/` (landing page, plans), then web banking: statements, profile management, self-service |
| **Admin Portal** (operations) | Next.js + TypeScript | KYC, support, risk, ops; hosts the Admin AI Agent interface |
| **Developer Portal** (partners) | Next.js | API access, API docs, integration docs, partner onboarding, sandbox guides |
| **AI Assistant** (in app) | Natural language, voice and text | Balance queries, spending explanations, transaction search, subscription insights, payment preparation, multilingual help, contextual support |
| **Notifications** | Push, SMS, email, in-app | Customer messages |

### 4.1 Admin Portal users
- support agents
- KYC analysts
- fraud analysts
- operations managers
- auditors
- admins

Responsibilities:
- customer lookup
- KYC review
- support case management
- fraud investigations
- operational dashboards
- audit access
- Admin AI Agent interface

---

## 5. Edge layer

The secure entry point for all client traffic.

**CDN · WAF · API Gateway · Rate Limiting · Device Attestation · Request Validation · API Versioning · Routing · TLS Termination**

**Rule: clients never talk directly to BOA systems.** All traffic enters through Fortis-controlled APIs first.

---

## 6. Core platform services

*Microservices powering the Fortis digital banking experience.*

| # | Service | Responsibilities |
|---|---|---|
| 6.1 | **Identity** | Registration, authentication, OTP, PIN management, biometric enablement, device binding, session management, token issuance |
| 6.2 | **KYC / Onboarding** | CIN (ID) verification, document OCR, selfie + liveness, AML screening, manual review workflow, risk profiling, contract / e-sign orchestration |
| 6.3 | **Customer** | Customer profile, preferences, language, risk profile, BOA customer references, consent management |
| 6.4 | **Account** | Account overview, balance and IBAN / RIB, account details and status, account statements, account aggregation |
| 6.5 | **Payments** | Transfers (Fortis-to-Fortis and to BOA), cardless (QR), bill payment, P2P, mobile top-up, scheduled payments |
| 6.6 | **Card** | Virtual and physical cards, freeze / unfreeze, limits management, PIN management, card lifecycle, online / contactless / international toggles |
| 6.7 | **Transaction** | History, normalization, AI enrichment, categorization, search and filters, statements |
| 6.8 | **Notification** | Push, email, SMS, in-app messages, templates |
| 6.9 | **Risk & Fraud** | Fraud detection, behavior analysis, velocity checks, AML screening coordination, case management |
| 6.10 | **Support** | Customer support, ticket management, live chat, AI copilot (agent), knowledge base |
| 6.11 | **Audit** | Immutable logs, compliance records, access tracking, admin actions, audit trail (including AI and support access) |

> Note: the diagram's last two boxes are mislabeled. The box titled "Audit Service" shows Support items, and the box titled "Auth Service" shows Audit items. This document follows the written spec: one **Audit Service** (6.11). Auth lives inside **Identity** (6.1).

### 6.1 Identity — rules
- support MFA
- step-up authentication for sensitive actions
- never store raw secrets (PINs, OTPs, tokens) in logs

### 6.2 KYC — rules
Regulated onboarding may ultimately depend on BOA-approved KYC flows. The KYC service orchestrates; BOA (and the KYC provider) decide.

### 6.3 Customer — rules
Customer profile data may exist in Fortis, but **BOA remains the banking identity authority** when needed.

### 6.4 Account — rules
**Fortis does not own the authoritative ledger.** BOA is the source of truth for balances and account states. Fortis may cache, but never treat a cache as authoritative.

### 6.5 Payments — rules
Every payment must support:
- **idempotency** (idempotency key on every create)
- **risk checks** (Risk & Fraud before submission)
- **step-up auth** (biometric / PIN for execution)
- **an explicit state machine** (e.g. `DRAFT → PENDING_AUTH → SUBMITTED → COMPLETED | FAILED | REJECTED`)

### 6.6 Card — rules
**Fortis never stores full card data** (PAN, CVV, PIN). Use tokenized references from the card processor / BOA.

### 6.7 Transaction — value-add
Fortis enriches raw BOA transactions with merchant normalization, categories, better descriptions, receipt matching, and spending intelligence.

### 6.8 Notification — examples
- transfer completed
- card frozen
- suspicious activity alert
- KYC status update

### 6.9 Risk & Fraud — role
A digital risk layer that **complements** BOA's fraud controls; it does not replace them.

### 6.11 Audit — rule
**Every sensitive operation generates an audit record.** This includes admin actions, support access to customer data, and every AI tool call.

---

## 7. Event bus

**Technology:** Kafka.

Use it for **asynchronous events**, not for every synchronous user action.

| Topic | Example producer |
|---|---|
| `customer.created` | Customer |
| `kyc.verified` | KYC / Onboarding |
| `account.updated` | Account |
| `transfer.completed` | Payments |
| `card.frozen` | Card |
| `transaction.created` | Transaction |
| `fraud.alert` | Risk & Fraud |
| `notification.requested` | any service |

**Consumers:** notifications, audit logging, analytics, AI processing, support workflows.

---

## 8. AI platform layer

*Embedded AI across customer experience, risk, and operations.* AI is a first-class part of the architecture, not an afterthought.

| # | Component | Capabilities |
|---|---|---|
| 8.1 | **AI Assistant** (customer) | Natural-language banking, transaction queries, spending insights, payment assistance, product explanations (Arabic, French, English) |
| 8.2 | **AI Orchestrator** | Intent detection, context retrieval, tool selection, policy enforcement, response generation |
| 8.3 | **AI Tool Gateway** | Secure tool execution, access control, data filtering, audit logging, deterministic APIs only |
| 8.4 | **AI Policy Engine** | Action permissions, content moderation, risk-based controls, biometric requirements, safety guardrails |
| 8.5 | **AI Financial Intelligence** | Spending analysis, budgeting insights, subscription detection, cash-flow summaries, unusual-spending alerts, recurring-payment detection |
| 8.6 | **AI Transaction Classification** | Merchant normalization, category prediction, location enrichment, receipt matching, continuous learning |
| 8.7 | **AI RAG / Knowledge Base** | Product docs, fees and terms, support procedures, vector search, multilingual support |
| 8.8 | **Admin Operations AI Agent** | Customer investigation, KYC review assistance, fraud case assistance, support case resolution, operational insights, guided troubleshooting |
| 8.9 | **Ops AI Copilot** (internal) | Customer investigation, KYC review assistance, fraud case analysis, support agent copilot, operational insights |

### 8.1 AI Assistant (customer)

Example requests:
- "What is my balance?"
- "How much did I spend on food this month?"
- "Show my last transactions."
- "Why was this payment declined?"
- "Prepare a transfer to Yassine."
- "Explain this transaction."

**Golden rule: the AI can *prepare* financial actions; it never silently *executes* them.**

| Allowed | Not allowed without the explicit deterministic flow |
|---|---|
| prepare a transfer | send money |
| draft a transfer confirmation | disable controls |
| fetch insights | bypass fraud checks |
| explain events | modify KYC state |

### 8.2 AI Orchestrator — example flow

User: *"Send 200 MAD to Yassine."*

1. detect the transfer intent
2. identify Yassine (`findRecipient`)
3. fetch the balance
4. prepare a transfer draft (`prepareTransfer`)
5. ask the user for confirmation
6. hand off to the **deterministic payment flow** (Payments service, step-up auth). The AI is no longer involved.

### 8.3 AI Tool Gateway

**LLMs never get unrestricted database access.** They only call whitelisted, typed tools.

| Allowed tools | Forbidden capabilities |
|---|---|
| `getBalance` | raw SQL |
| `getTransactions` | unrestricted data reads |
| `searchTransactions` | executing a transfer without auth |
| `getSpendingSummary` | editing compliance records |
| `findRecipient` | bypassing policy checks |
| `prepareTransfer` | |
| `getCards` | |
| `explainTransaction` | |
| `getBills` | |
| `contactSupport` | |

Every tool call is scoped to the authenticated caller, filtered, and written to the audit log.

### 8.4 AI Policy Engine — example policy

| Request | Decision |
|---|---|
| "What is my balance?" | allowed |
| "Show recent transactions" | allowed |
| "Prepare transfer of 100 MAD" | allowed (draft only) |
| "Execute transfer" | requires confirmation + biometric auth |
| Large transfer | requires a stronger risk flow |

### 8.5 AI Financial Intelligence — example outputs
- "You spent 18% more on restaurants this month."
- "We detected 3 active subscriptions."
- "Your transport spending increased versus last month."

### 8.6 AI Transaction Classification — example

Raw BOA line: `MARJANE MARKET 21993 CASA`

| Field | Enriched value |
|---|---|
| merchant | Marjane |
| category | Groceries |
| location | Casablanca |

Benefits: a cleaner UI, better search, better analytics, smarter support answers.

### 8.7 AI RAG / Knowledge Base

Sources:
- product documentation
- fees and terms
- support procedures
- internal help docs
- compliance-approved customer guidance

Implementation: embeddings + vector search (see §14 for pgvector vs Pinecone).

### 8.8 Admin Operations AI Agent — the key admin feature

**Users:** support agents, KYC reviewers, fraud analysts, operations managers, admins.

**Example 1 — support investigation**
> "Why can customer FT-18931 not send money?"

The agent checks KYC status, account state, latest transfer attempts, risk flags, card and account restrictions, and service errors. It answers:
- KYC pending review
- last transfer failed due to risk hold
- **recommended next step:** review KYC case `KYC-22911`

**Example 2 — fraud investigation**
> "Summarize why this transaction was flagged."

It answers with the signals: new device, unusual amount, first transfer to this beneficiary, outside the normal time window, elevated risk score.

**Example 3 — support summarization**
> "Summarize this customer's last 5 support interactions."

It answers with an issue summary, previous actions, unresolved items, and recommendations.

**The agent does:** assist humans, explain findings, summarize cases, recommend next steps.

**The agent never:**
- autonomously approves KYC
- autonomously unblocks high-risk transfers
- overrides fraud decisions outside proper workflows
- modifies audit logs
- bypasses role permissions (it inherits the calling admin's RBAC scope, never more)

**Human-in-the-loop rule:** the Admin AI is an **operations copilot, not an autonomous administrator.**

### 8.9 Ops AI Copilot
Overlaps with the Admin AI Agent and is broader: support case assistance, KYC guidance, fraud case explanations, knowledge-base answers, ops dashboard summaries.

---

## 9. Banking Provider Abstraction Layer

*The interface to Bank of Africa and other banking providers.* One of the most important ideas in the architecture.

### 9.1 Purpose
Decouple Fortis business logic from BOA-specific implementations. **No service calls BOA directly; everything goes through `BankingProvider`.**

### 9.2 Providers

| Provider | Environment | What it is |
|---|---|---|
| **Mock BOA Provider** | Development | Simulated core banking, fake accounts and cards, test data, **full feature parity** with the real interface |
| **BOA Sandbox Provider** | Testing | Integration with the BOA sandbox, real API contracts, testing and certification, end-to-end flows |
| **BOA Production Provider** | Live | Bank of Africa core banking, secure network connection, production APIs, monitoring and SLAs |

The provider is selected by configuration (e.g. `BANKING_PROVIDER=mock | sandbox | production`), never by code changes.

### 9.3 Interface

The interface groups six APIs: **Accounts, Balance, Transactions, Transfers, Cards, KYC**.

```ts
interface BankingProvider {
  // Accounts / Balance
  getAccount(customerId: string): Promise<Account>;
  getBalance(accountId: string): Promise<Balance>;

  // Transactions
  getTransactions(accountId: string): Promise<Transaction[]>;

  // Transfers
  createTransfer(request: TransferRequest): Promise<TransferResult>;

  // Cards
  getCards(customerId: string): Promise<Card[]>;
  freezeCard(cardId: string): Promise<Card>;
  unfreezeCard(cardId: string): Promise<Card>;
  updateCardLimits(cardId: string, limits: CardLimits): Promise<Card>;
}
```

> **Proposed additions (not in the original spec, which stops here).** These cover the KYC API shown in the diagram and the idempotency rule from §6.5:
> ```ts
>   // KYC
>   submitKyc(customerId: string, kyc: KycSubmission): Promise<KycStatus>;
>   getKycStatus(customerId: string): Promise<KycStatus>;
>
>   // Transfers — status polling + idempotency
>   getTransfer(transferId: string): Promise<TransferResult>;
>   // TransferRequest must carry an `idempotencyKey: string`
> ```

---

## 10. Data layer

*Storage, streaming, and infrastructure.*

| Store | Used for |
|---|---|
| **PostgreSQL** (multiple schemas) | customers, accounts (references and cache, not the ledger), cards (tokens only) and notifications, AI metadata, audit |
| **Redis** | sessions, cache, rate limiting, temporary data, distributed locks |
| **Object storage** (S3-compatible) | KYC documents, statements, receipts, support attachments — **encrypted storage** |
| **Vector store** | knowledge base, embeddings, RAG documents, semantic search |
| **Monitoring stack** | Prometheus, Grafana, Loki / ELK, Sentry, OpenTelemetry |
| **Infrastructure** | Docker (dev), Kubernetes (prod), Terraform (IaC), multi-environment |

---

## 11. Cross-cutting concerns

| Area | Requirements |
|---|---|
| **Security** | OAuth2 / OIDC, MFA and biometrics, encryption in transit (TLS 1.3), secrets management, WAF and DDoS protection |
| **Observability** | OpenTelemetry, Prometheus + Grafana, logs (Loki / ELK), tracing, alerting |
| **CI/CD & DevOps** | GitHub Actions, Docker, Kubernetes (prod), Terraform (IaC), automated testing |
| **Compliance & Audit** | immutable audit logs, regulatory reporting, data retention, GDPR and local compliance, access control (RBAC / ABAC) |

---

## 12. External services

| Service | Used by |
|---|---|
| KYC provider | KYC / Onboarding |
| SMS provider | Identity (OTP), Notification |
| Email provider | Notification |
| Push notifications (FCM / APNs) | Notification |
| Card processor | Card (tokenized) |
| AML / sanctions | KYC, Risk & Fraud |
| Other partners | Payments (bills, top-up), etc. |

---

## 13. Bank of Africa integration

**Bank of Africa — BMCE Group.** Reached only through the Banking Provider Abstraction Layer (§9).

BOA provides:
- core banking system
- account management
- payment rails (domestic / international)
- card management
- KYC / AML
- fraud systems
- settlement and ledger (**system of record**)

---

## 14. Open decisions

Items the spec leaves unresolved. Decide them, then update this file.

1. **Vector store:** the spec (§8.7) says **pgvector**; the diagram says **Pinecone**. Recommendation for the prototype: pgvector, because it adds no extra vendor and reuses Postgres.
2. **Microservices vs modular monolith for the prototype:** the diagram shows microservices + Kafka + Kubernetes. For a prototype, a modular monolith with the same service boundaries (and an in-process event bus behind a Kafka-compatible interface) is much faster to build and can be split later.
3. **Spec continuation:** the original spec stops at §9.2. Anything after it (detailed data models, API contracts, roadmap) still needs to be written.
4. **LLM provider** for the AI layer (all AI calls go through the AI Orchestrator / Tool Gateway regardless of the provider).
5. **Local compliance:** the diagram says "GDPR and local compliance". Confirm the exact Moroccan data-protection requirements with BOA.
6. **Subscription tracker vs neobank:** the mobile UI/UX design (§2.2) ships a subscription tracker that works "with no bank login". Decide how and when the banking features (Cards, Pay, onboarding with KYC) join the app, and how "no bank login" fits with the BOA positioning in §1.2. Until then, the app runs on demo data in memory. It needs a subscriptions service, a receipt-extraction AI tool behind the Tool Gateway, and Gmail OAuth before it can go live.

---

## 15. Non-negotiable rules (checklist for every change)

1. **BOA is the source of truth** for balances, accounts, and the ledger. Fortis never owns the ledger.
2. **Everything banking goes through `BankingProvider`.** No direct BOA calls; the Mock provider has full feature parity.
3. **Clients never reach BOA directly.** All traffic passes through the Edge Layer.
4. **No full card data stored.** Tokens only.
5. **Payments are idempotent**, risk-checked, step-up authenticated, and state-machine driven.
6. **AI prepares, humans confirm.** AI never executes money movement, KYC decisions, or fraud overrides.
7. **AI only uses whitelisted tools** via the Tool Gateway. No raw SQL or unrestricted reads.
8. **The Admin AI inherits the admin's permissions** and never exceeds them.
9. **Every sensitive operation is audited**, including every AI tool call and every support access to customer data. Audit logs are immutable.
10. **No secrets in logs or source.** Secrets live in secrets management / `.env`.
11. **Mobile app = 4 tabs:** Home, Subs, Insights, Profile (plus the centre Add-receipt button). See §2.2.
12. **Multilingual from day one:** Arabic (RTL), French, English.

---

## 16. Repository layout

The repo is grouped into five top-level sections — **`ai/`, `backend/`, `frontend/`, `mobile/`, `database/`** — plus `shared/` for code every section uses. Details are in [`README.md`](README.md).

```
ai/          AI platform layer (§8)
backend/     API, core services, event bus, BOA provider, observability
frontend/    web, admin portal, developer portal (Next.js)
mobile/      React Native + Expo app
database/    Postgres schemas + migrations
shared/      contracts (domain types) + i18n — used by every section
infra/  docs/  tests/
```

| Diagram layer | Folder |
|---|---|
| Client Layer — mobile | `mobile/` |
| Client Layer — web | `frontend/web`, `frontend/admin`, `frontend/developer-portal` |
| Edge Layer (API entry) | `backend/api` (CDN / WAF / gateway are infrastructure, in `infra/`) |
| Core Platform Services | `backend/services/<service>` — one package per service in §6 |
| Event Bus | `backend/events` |
| AI Platform Layer | `ai/<component>` — one package per component in §8 |
| Banking Provider Abstraction | `backend/banking-provider` |
| Data Layer | `database/`, `infra/docker` |
| Cross-cutting | `backend/observability`, `.github/workflows`, `infra/` |

Shared domain types live in `shared/contracts`, translations in `shared/i18n`.

For now the services run together inside `backend/api` as a modular monolith (proposed in [ADR 0001](docs/adr/0001-modular-monolith-first.md), §14 item 2). Each one stays a separate package so it can be split out later.
