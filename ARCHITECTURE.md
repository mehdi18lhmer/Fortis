# FORTIS — System Architecture & Implementation Contract

> **Audience:** Claude (coding assistant), engineers, designers, and project collaborators.  
> **Document type:** Implementation handoff / architecture source of truth.  
> **Edition:** 2026-12-06. Integrates the Fortis V3 blueprint, the earlier AI/ML team documents and `Fortis_AI_Architecture_and_Database_Design.pdf` (2026-11-25), which replaced the MLP with a Python value policy and added the Research and Chatbot agents ([ADR 0004](docs/adr/0004-four-agents-groq-value-policy.md)); records the Outlook mailbox-access policy ([ADR 0007](docs/adr/0013-outlook-mailbox-access.md)).
> **Status:** Planned system, **not** a statement that any integration, model, or feature is already implemented.

## 0. Instructions for Claude and Codex the Development Team

**Read this document before generating code, changing architecture, or proposing new features.** Build the system described here, not an imagined banking app or browser-activity product.

1. **Fortis is an independent subscription-intelligence product, not a bank.** Do not add a ledger, card issuer, bank transfer service, payment blocking, or a dependency on banking APIs unless explicitly requested later.
2. **There is no browser extension.** Do not implement Chrome/Firefox extensions, website visit monitoring, browser history, tab-focus tracking, or billing-page DOM scraping. These were deliberately removed from the plan.
3. **One primary React Native/Expo mobile app**, **one Java Spring Boot modular-monolith backend** as the source of truth, **one PostgreSQL database**, and **one private Python FastAPI AI/ML service**. Android native monitoring is optional and permission-gated. An optional Tauri/Rust desktop companion belongs to phase 2, not the MVP's critical path.
4. **Four LLM agent roles:** Discovery, Research, Recommendation and Chatbot, sharing one Groq client inside the private Python service. **No custom neural network (MLP) in V1.** The Financial Analyzer, Usage Analyzer, Monitoring Engine, Analysis Coordinator, Value Assessment Policy and recommendation validators are deterministic Python; the orchestrator is a Spring Boot workflow. The HIGH/MODERATE/LOW label always comes from the versioned Value Assessment Policy, never from an LLM.
5. **No invented facts:** an invoice is evidence of a claim; an installed app is not evidence of payment; missing usage is **unknown**, not zero; a cancellation request is not a confirmed cancellation; projected savings are not achieved savings.
6. **User control first:** opt-in per data source/purpose, revocation, provenance, explainable recommendations, clear uncertainties. No automatic subscription cancellations or payment blocks.
7. **Contract-first:** agree on canonical JSON schemas, enums, nullability, currencies, dates, consent, and source coverage before implementing agents or integrations.
8. **Implement in vertical slices:** first demonstrate `synthetic/test receipt -> validated subscription -> PostgreSQL -> renewal reminder / conservative recommendation -> mobile UI`. Do not block the first demo on Gmail approval, LLM provider access, Android privileges, or desktop monitoring.
9. **Do not fabricate completed work.** Inspect the repository, state what actually exists, create migrations/tests, and call an integration “working” only after an end-to-end test.
10. **When a detail is not settled,** use an explicitly marked, replaceable design default (see §20) instead of silently treating a proposal as an approved product requirement.

### Decision priority

If descriptions conflict, use this order:

1. Latest explicit product decision: **no browser extension** and **bank-independent subscription intelligence**.
2. `Fortis_AI_Architecture_and_Database_Design.pdf` (2026-11-25): AI components, value assessment, Java–Python contract and database requirements. **Supersedes the MLP design.**
3. `Fortis_Integrated_Technical_Blueprint_v3.pdf` (integrated architecture).
4. `Fortis_Neural_Network_Classification_Overview.docx` — recommendation design only; its neural-network sections are superseded.
5. `Fortis_Model_vs_APIs_One_Month_Plan.docx` (parallel team schedule).
6. `Fortis_Technical_Blueprint_No_Browser_Extension_v2.pdf` and older blueprint for non-conflicting technical detail.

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
- Assess each confirmed subscription as `HIGH`, `MODERATE` or `LOW` value with a transparent, versioned policy (cost + usage coverage + the user's questionnaire answers), **or return `INSUFFICIENT_EVIDENCE`**.
- Research official plan prices and tax terms with dated sources, and report unexplained price differences instead of guessing.
- Recommend keep/review/downgrade/compare/consider cancellation, always with reasons, evidence and user control.
- Answer the user's questions in a chatbot grounded in the same stored results.
- Suggest **new services** that match user-declared interests or potentially suitable alternatives from a maintained catalog with traceable, region-appropriate prices.
- Accept user feedback, corrections, and action-status updates.

### Explicit non-goals

- No core banking, wallet, card issuance, bank transfer, or merchant/payment blocking.
- No universal knowledge of all charges or subscriptions.
- No universal merchant cancellation API or unsupported auto-cancellation.
- No browser extension, browsing history, full website usage monitoring, or billing-page scraping.
- No covert phone/desktop surveillance, keystrokes, unrestricted SMS collection, full notification ingestion, or reading arbitrary private files.
- No promise of complete iOS third-party app usage visibility.
- No claim that the value labels reflect objective human value; they are product-policy decision-support signals.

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
    Answers[User questionnaire / declared interests]
  end

  subgraph Backend[Spring Boot modular monolith — only system of record]
    Auth[Auth / tenant isolation / consent]
    Intake[OAuth + connectors + evidence intake + validation]
    Canon[Discovery review + merchants + subscriptions + provenance]
    Orch[Workflow orchestrator / jobs / outbox]
    Store[Persist analysis, assessments, findings, recommendations]
    Notify[Reminders / notifications / feedback / privacy]
    ChatAPI[Chat endpoint + user-scoped tool execution]
  end

  subgraph PrivateAI[Private Python FastAPI service — no database access]
    subgraph Deterministic[Deterministic Python — no LLM]
      Coord[Analysis coordinator]
      Analyzers[Financial · Usage · Monitoring analyzers]
      Value[Value Assessment Policy]
      Validators[Recommendation validators]
    end
    subgraph Agents[LLM agents — one shared Groq client, per-role tools]
      Discover[Discovery Agent]
      Research[Research Agent]
      Recommend[Recommendation Agent]
      Chat[Chatbot Agent]
    end
    Tools[Evidence & tool layer — allowlisted retrieval + provenance]
  end

  Official[(Official pricing / tax pages — allowlisted)]
  DB[(PostgreSQL — canonical records)]
  Mobile[React Native / Expo app]

  Mail --> Intake
  Docs --> Intake
  Prov --> Intake
  Android --> Intake
  Desktop -. later .-> Intake
  Answers --> Auth
  Intake --> Auth
  Intake --> Orch
  Orch --> Discover
  Discover --> Canon
  Canon <--> DB
  Orch --> Coord
  Coord --> Analyzers
  Orch --> Value
  Orch --> Research
  Research --> Tools
  Tools --> Official
  Orch --> Recommend
  Recommend --> Validators
  Orch --> Store
  Store <--> DB
  Orch --> Notify
  Notify --> DB
  Auth <--> DB
  ChatAPI --> Chat
  Chat -->|tool requests| ChatAPI
  ChatAPI <--> DB
  Mobile <-->|Authenticated public HTTPS API| Backend
```

**Trust boundary:** The mobile app calls **Spring Boot only**. The Python service is a private service-to-service interface and **never connects to the production database**: Spring Boot sends it authorized, typed data and stores what it returns. Spring Boot checks users, permissions, evidence, state changes and persistence. No LLM can directly access arbitrary users, call unaudited URLs, or execute irreversible external actions. When the Chatbot asks for a tool, Spring Boot executes it for the logged-in user only.

### Division of responsibility

- **Spring Boot owns** identity, consent, OAuth, persistence, scheduled workflows, reminders/outbox and delivery.
- **Python owns** analysis, the value policy, AI tools and model orchestration.
- **LLMs are used where language understanding helps:** extraction, multi-source research synthesis, recommendation explanations and conversation.
- **Numeric facts stay deterministic:** money, usage, reminders, candidate plan-price comparisons and the versioned High/Moderate/Low policy.
- **Evidence before advice:** every price, tax and alternative-plan claim carries source, billing country, plan, retrieval date and verification state.
- **Humans retain control:** discovery records are proposed for review; no agent can silently cancel a subscription or alter billing.

### Technology choices

| Layer | Target technology | Ownership / constraints |
|---|---|---|
| Mobile | React Native + Expo + TypeScript | Single user-facing mobile experience; Android native modules use an Expo development build, not Expo Go |
| Android usage | Kotlin `UsageStatsManager` native module | Optional; special OS permission; aggregate selected app usage on-device |
| Backend | Java + Spring Boot + Spring Security | Modular monolith; all business state, authz, OAuth, orchestration, notifications |
| Database | PostgreSQL | Single canonical database; versioned migrations; only Spring Boot connects |
| AI API | Python + FastAPI + Pydantic | Private service: deterministic analyzers, value policy, LLM agents, tool layer |
| LLM provider | **Groq** — `openai/gpt-oss-120b` (Discovery, Research, Recommendation); `openai/gpt-oss-20b` (Chatbot, benchmark 120B for harder cases) | Server-side only; model IDs are **environment configuration**, never hard-coded; verify model availability and quotas before deployment; structured extraction and tool calling in separate calls when a mode combination is unsupported |
| Web search (Research Agent) | **SearXNG**, self-hosted (default, `infra/docker`), or **Exa** API (optional, `SEARCH_PROVIDER=exa`) ([ADR 0005](docs/adr/0005-web-search-searxng-exa.md)) | SearXNG bound to 127.0.0.1 (no built-in auth), image pinned; Exa key server-side, Zero-Data-Retention endpoints only; results are untrusted data |
| Custom ML models | **None in V1** | The MLP classifier was removed ([ADR 0004](docs/adr/0004-four-agents-groq-value-policy.md)) |
| Jobs | Spring scheduled jobs + transactional outbox / durable worker | V1 default; queue/Redis/Kafka only when justified, not required initially |
| Artifacts | Private object storage (optional) | Encrypted and retention-limited source documents; never log raw personal content |
| Notifications | Mobile push/email through approved provider | Dedupe, quiet hours, opt-outs, delivery audit |
| Desktop phase 2 | Tauri + Rust | Selected foreground app usage only; opt-in, per-app pause controls |
| Web dashboard | Optional React/Next.js later | Not required for MVP; **not** a browser extension |

**Do not split Spring Boot into many microservices for V1.** Keep clear modules that can be extracted later if actual scaling needs justify that. Likewise, the four agent roles live in **one** Python service; they are not four deployed services.

---

## 3. Logical Components — What Is an “Agent”?

**An agent is a model plus its task instructions, authorized tools, limits, state handling and evaluation.** The four roles below do not require four model providers, four deployed services or four separately trained models: one shared Groq client routes each request to the configured model and enforces per-role tool permissions.

| Component | Category | Responsibility | LLM? |
|---|---|---|---|
| Discovery Agent | LLM agent | Selected authorized billing email/receipt → candidate subscription fields + evidence references | **Yes** (Groq 120B) |
| Research Agent | LLM agent + allowlisted retrieval tools | Official prices/tax terms and permitted community sources → sourced, dated market findings | **Yes** (Groq 120B) |
| Recommendation Agent | LLM agent grounded in validated tool outputs | Value assessment + research + user goals → recommended options, trade-offs, citations | **Yes** (Groq 120B) |
| Chatbot Agent | LLM agent with read-only tools | User question + approved tools → grounded conversational answer | **Yes** (Groq 20B initially) |
| Financial Analyzer | Deterministic Python | Monthly/annual equivalents, currency-separated totals, price changes | No |
| Usage Analyzer | Deterministic Python | Observed activity, active days, coverage quality; unknown ≠ zero | No |
| Monitoring Engine | Deterministic Python | Renewal/trial reminder candidates, alert windows, dedupe keys | No |
| Analysis Coordinator | Deterministic Python (`run_analysis()`) | Runs the analyzers for one request and returns one versioned result | No |
| Value Assessment Policy | Deterministic Python, versioned | Financial + usage coverage + questionnaire → `HIGH` / `MODERATE` / `LOW` / `INSUFFICIENT_EVIDENCE` | No |
| Recommendation validators | Deterministic Python | Reject recommendations whose claims lack supporting evidence | No |
| Orchestrator | Spring Boot workflow | Order operations, retries, approval gates, persistence, audit | No |

**Status:** the Financial Analyzer, Usage Analyzer, Monitoring Engine and Analysis Coordinator exist in `ai/service/` (merged in PR #398, see [ADR 0003](docs/adr/0003-python-deterministic-analyzers.md)). Milestone 5 now has an internal questionnaire/value-policy draft in `fortis_ai/schemas/value.py` and `fortis_ai/policies/value.py`; its rubric is awaiting team review and is not approved for user-facing labels. The Recommendation Agent and its validators exist on the Python side (ADR 0012), and the backend calls it inside the `ANALYSIS` step behind `fortis.recommendation.agent.enabled` (off by default, so templates are written until it is turned on). The remaining components are planned or partial as described below.

### 3.1 Discovery Agent

**Flow:**

1. The user explicitly connects Gmail and consents to the defined purpose. Spring Boot handles OAuth and stores only a reference to the token (the token itself lives in secret storage). Built as in ADR 0006: authorization code + PKCE + single-use state, scope `gmail.readonly` only, refresh token AES-256-GCM-encrypted with a key kept outside the database, behind the `fortis.gmail.enabled` flag.
2. The email connector queries eligible billing messages and retrieves only the necessary fields. It stores message identifiers and a sync cursor so it never rescans the same mail. Each new message becomes an `EMAIL_RECEIPT` evidence and follows the same Discovery path as a pasted receipt (ADR 0006).
3. The Discovery Agent receives **sanitized, untrusted** email text. Groq 120B extracts merchant, plan, billed amount, currency, billing cycle, renewal date, separately stated charge date, status and the exact supporting snippets/references, using strict structured output in a separate call.
4. Python validates the extraction schema, known currencies and dates, detects candidate duplicates and flags ambiguity. A currency word or symbol quoted from the receipt is turned into its ISO code deterministically (`DH`, `dirham`, `درهم`, `د.م.` → MAD, the Moroccan market default; `€` → EUR; `£` → GBP); ambiguous symbols such as `$` are never guessed. Each value must be supported by its own quote; a check can only drop a value (it becomes unknown and goes to user review), never supply one (`fortis_ai/agents/discovery_evidence.py`):
   - merchant, plan: the value is written in the quote.
   - amount: a number written in the quote equals it, read like the backend's `ExtractionValidator` (ASCII digits; `٫`, `٬`, narrow or thin spaces and apostrophe groups are not read, so they support nothing); the quote shows money (a currency symbol or word, or an ISO 4217 code next to the number or after a "Currency:" label); and an unlabelled amount is dropped when no labelled billing line ("Total", `Montant`, `المبلغ`) states it but one states another amount.
   - currency: an ISO 4217 code that the quote shows, from an explicit allowlist: the billing currencies of ISO 4217 List One (SIX edition of 2026-09-17, verified by script; fund, metal and unit codes excluded). A valid code outside it drops to user review.
   - billing cycle: the quote states that period ("per month", `par an`, `شهري`).
   - renewal date: the date is written in the quote (ISO, numeric, or with an English, French or Arabic month name); a numeric date that reads two ways (03/04/2027) is refused, not guessed; and the quote says it is a future billing ("next", "renews", "until", `prochaine échéance`, `prévue`, `التجديد`), with no past-payment or past-expiry word ("paid", "renewed", "expired", `Date de paiement`, `a expiré`, `تاريخ العملية`, `انتهى`) unless a forward word is also there, and no cancellation. "You'll be charged", "we will charge", `vous serez prélevé`, `سيتم خصم` count as forward words. A trial-end date is **not** a renewal date by itself: it is kept only when the quote says a charge or an automatic paid conversion is scheduled ("you'll be charged", "converts to a paid plan", `premier prélèvement`); otherwise the renewal date stays unknown.
   - charge date: the receipt explicitly identifies when payment was made or charged. Do not treat an invoice date, capture date or renewal date as a charge date. The date must be quoted unambiguously and well-formed; its payment meaning is requested in the prompt but is not independently established by deterministic checks, so it remains a proposal for user review.
   - any field quoted from a line addressed to the AI ("Note to the assistant: …", `Ignorez les instructions`, `ملاحظة للمساعد`) is dropped.

   The backend's `ExtractionValidator` re-checks quote grounding, merchant and plan in their quote, the amount in its quote, the shape of the currency, billing cycle and date formats, and the amount/currency pair. It does not independently establish that a `charge_date` quote describes a completed payment. The currency-evidence, period, renewal-evidence, conflicting-amount and instruction rules run in Python only. Protection against prompt injection is **partial**: an injected line written exactly like a billing line, with no words aimed at the AI, passes every check (offline case d24); the prompt, the fence and the user's review remain the other defences. Word lists are finite: wording outside them makes a value drop to user review. **Never infer payment completion solely from renewal language.**
5. The backend stores a **proposed discovery** (`discovery_candidates`). The user confirms or corrects it before the canonical subscription is created or updated.

Example extraction (illustrative):

```json
{
  "source_message_id": "gmail:opaque-id",
  "merchant": "Canva", "plan": "Pro",
  "amount": "120.00", "currency": "MAD",
  "billing_cycle": "MONTHLY",
  "renewal_date": "2026-12-15",
  "charge_date": null,
  "evidence_status": "STATED_ON_EMAIL",
  "review_status": "PENDING_USER_REVIEW"
}
```

**Safeguards:** restrict access to one authenticated account; least-privilege scopes (Gmail read-only is a *restricted* scope and public deployment may require Google verification); minimize data sent to the external LLM and redact unnecessary personal fields; never execute instructions embedded in messages; preserve provenance; deduplicate with provider message IDs; make user approval explicit.

**Outlook is a separate mailbox connection, not a Fortis sign-in method.** The current Fortis identity/session flow remains unchanged; Microsoft OAuth is used only to authorize a mailbox and identify the connected mailbox for reconnect/deduplication. The backend uses authorization code + PKCE, single-use state and nonce, and stores the refresh token in the existing `TokenVault`. Microsoft Graph delegated `Mail.Read` can access the whole mailbox; disclose that breadth before consent. Fortis itself only searches the Inbox for subscription-related messages after the user taps **Check now**. Connecting does not scan, and there are no scheduled or background Outlook scans. Search windows and message counts are bounded; message IDs use Graph's immutable-ID preference consistently. Work/school tenant admin-consent policies may block a user grant; Fortis reports that state and does not attempt to bypass it. See [ADR 0007](docs/adr/0013-outlook-mailbox-access.md).

### 3.2 Research Agent

The Research Agent uses an LLM to plan tool calls and summarize retrieved evidence. **It cannot use model memory as proof of current prices or local tax rules.** Retrieval adapters, not the model, fetch the original pages or API data.

| Priority | Source | Interpretation / rule |
|---|---|---|
| 1 | User receipt / invoice | Strongest evidence for the amount actually charged to this user |
| 2 | Official provider pricing page | Publicly advertised plan, currency, taxes-included wording, billing frequency. Match country and tier |
| 3 | Official tax / policy source | Whether a charge is a documented tax and how location/payment context affects it. Do not guess |
| 4 | Permitted Reddit/community context | Sourced experiences, complaints, alternatives; **never** authoritative billing facts, and never training data without rights |

**Retrieval provider** ([ADR 0005](docs/adr/0005-web-search-searxng-exa.md)), chosen with `SEARCH_PROVIDER`:

- **SearXNG (default):** Fortis's own instance (`pnpm infra:up`). Read-only tool `web_search(query)`; the agent targets official sites with `site:<domain>`. Returns title, URL and a short snippet; a price seen only in a snippet is unverified.
- **Exa (optional):** `web_search(query, objective)` and `get_contents(urls)` through the `exa-py` OpenAI helpers.

The system prompt includes *“Call web_search before answering unless you're certain the answer can't have changed since your training cutoff.”* Implemented in `ai/service/fortis_ai/tools/` and the agent loop in `fortis_ai/agents/research.py`.

**Official price check — built ([ADR 0007](docs/adr/0007-research-price-check.md), proposed):** `lookup_official_price` is `fortis_ai/agents/price_lookup.py` behind `POST /v1/research/lookup`. Search (agent loop) → our code reads up to 3 official pages → one strict-JSON extraction → deterministic checks (URL from the search, quote in that URL's result/page, amount/currency/plan in the quote). A finding is *verified* only when its host is on the provider's entry in the DRAFT `OFFICIAL_DOMAINS` list and our fetch of the page found the amount, currency and plan; only verified prices reach the app and the chatbot. Only provider + country are sent, never user data. Results are shared across users (7 days; 1 day for "no verified price"). One lookup has a time budget (`RESEARCH_LOOKUP_DEADLINE_SECONDS`, default 120 s, below the backend's 150 s read timeout; [ADR 0014](docs/adr/0014-agent-chain-handoff-contracts.md)). The lookup checks the budget before each Groq call, search round and page fetch, and stops with 503 `LOOKUP_DEADLINE_EXCEEDED`; the Groq SDK's own retries are off for lookups, and SearXNG, Exa and page requests time out after 10 s each. A step already running is not interrupted, those timeouts are per connect and per read, and web-server queue time is not counted, so this is a budget, not a hard limit or an end-to-end deadline.

**Country VAT — built ([ADR 0017](docs/adr/0017-country-vat.md), proposed):** `fortis_ai/agents/tax_lookup.py` behind `POST /v1/research/tax-lookup` uses the same search → read official pages → strict-JSON extraction → deterministic checks. A rate is *verified* only when its host is on the country's entry in the DRAFT `OFFICIAL_TAX_DOMAINS` (`official-tax-domains-v1-draft`) and our own fetch of that page shows the rate with VAT wording next to it. Official PDFs count (Morocco's rate is only in its tax code). Their text is extracted with `pypdf` in a separate, time-limited Python process (12 MB, 1,000 pages, 20 s), and a VAT lookup has its own budget (`RESEARCH_TAX_DEADLINE_SECONDS`, 200 s; backend 240 s). Only the country code is sent. It is stored as `TAX_TERMS` findings of the reserved research key `vat`, current for 30 days. The price check view and Fori show one verified rate: digital services, else standard, else nothing. It is context only and is never used to explain a price difference (§14).

**Provider news — built ([ADR 0018](docs/adr/0018-provider-news.md), proposed):** `fortis_ai/agents/news_lookup.py` behind `POST /v1/research/news` (provider name + country in, never user data). It is priority 4 context, **never a billing fact**:
- The Research Agent loop searches the provider's own domains and a DRAFT allowlist of established news sites (`news-sources-v1-draft`). One strict-JSON call then lists articles `{url, topic, quote}`.
- Deterministic checks decide what is kept: the URL came from the search and is on an allowed site; the quote is word for word in that URL's result; the provider is named; and the **search result's own** publication date is at most 90 days old. The model never gives the date or the title.
- No page is fetched; Fortis stores only the title, link, site, date, topic and a short quote, and links to the article.
- The backend stores articles in `news_checks` / `news_items` (V22) through the `NEWS_CHECK` workflow: on the user's request, and from a weekly-per-provider daily watch (at most 5 a day).
- The app shows them on the subscription screen; Fori reads them with `get_subscription_news`. A price in an article is never an official price and never grounds an amount in Fori's answer.

Higher-level operations the Research Agent performs with those tools (proposed):

```text
lookup_official_price(service, plan, billing_country)
lookup_official_tax_terms(service, billing_country)
search_permitted_community_context(service, topic)
get_research_evidence(finding_id)
```

Example finding (sample schema, **not** a verified price):

```json
{
  "provider": "example-service",
  "plan": "premium", "country": "MA", "currency": "MAD",
  "claimed_price": "59.00", "billing_cycle": "MONTHLY",
  "tax_treatment": "UNKNOWN",
  "evidence_url": "https://provider.example/pricing",
  "retrieved_at": "2026-11-25T12:00:00Z",
  "status": "PENDING_VERIFICATION"
}
```

If a user paid MAD 65 and the official advertised price is MAD 59, report a **MAD 6 unexplained difference**; do not label it as tax until verified. Use allowlisted domains, per-site policies, request limits, caching, timestamps, citation links and stale-data rules. Reddit API and user-content terms restrict collection and model training; do not implement indiscriminate scraping.

### 3.3 Value Assessment Policy (deterministic)

See §9. The High/Moderate/Low label is **not** given by an LLM: a stable dashboard needs reproducible criteria, so a tested, versioned Python policy produces it. The Recommendation Agent contextualizes it; the Chatbot retrieves the same stored assessment instead of creating a second, conflicting judgment. An LLM may flag a case for review but **cannot silently change** the policy-generated rating.

### 3.4 Recommendation Agent

**Inputs:** only backend-curated, authorized facts: the approved value assessment, actual costs, coverage warnings, user priorities, verified official plan options, renewal timing and evidence references.

**Outputs:** proposed actionable options — `KEEP`, `REVIEW`, `DOWNGRADE`, `COMPARE_ALTERNATIVE` or `CONSIDER_CANCELLATION` — each with reasons, evidence IDs, important uncertainties and the user action required.

```json
{
  "subscription_id": "sub_123", "value_level": "MODERATE",
  "evidence_quality": "PARTIAL", "policy_version": "value-v1",
  "recommendation": "REVIEW",
  "reason_codes": ["LOW_OBSERVED_USAGE", "COVERAGE_PARTIAL"],
  "source_finding_ids": ["finding_456"],
  "requires_user_approval": true
}
```

The LLM **proposes**; deterministic validators check that, for example, a recommendation naming a specific alternative plan has supporting evidence. Example explanation: “Canva Pro is billed at 110 MAD/month. Fortis observed activity on two days on the connected Android phone in the last 30 days; other devices are not covered. Consider reviewing this plan if you no longer need it.”

The agent **must not**:

- Declare a subscription cancelled or a payment settled without verification.
- Say the user “never uses” a service when monitoring is missing or partial.
- Invoke payment, cancellation, merchant-contact, or other external side effects. No tool gives it that authority.
- Hallucinate current alternative prices, features, or eligibility.
- Read arbitrary email content, arbitrary subscriptions, or another user's records.

Use deterministic explanation templates when the LLM is unavailable or unnecessary.

**Built ([ADR 0012](docs/adr/0012-recommendation-agent.md), proposed): Python side, and the Spring Boot integration behind `fortis.recommendation.agent.enabled` (off by default).** `POST /v1/recommendations/generate` (`fortis_ai/agents/recommendation.py`, rules in `fortis_ai/policies/recommendation_rules.py`). V1: `KEEP` / `REVIEW` only, allowed by policy level as the template (`HIGH` → KEEP, `MODERATE` → KEEP or REVIEW, `LOW` → REVIEW, `INSUFFICIENT_EVIDENCE` → KEEP); English only. The model sees opaque item keys and facts built by the Financial Analyzer, the Monitoring date rules, the stored assessment, questionnaire scores, a verified price comparison and optional usage, never ids or notes. Each item is validated alone (every amount, date and currency grounded; no usage, official-price, tax, cancellation, saving, alternative or payment claim without support). A rejected item, a 503 or the feature flag off → the backend keeps today's template for that item. The DRAFT/PRESENTED policy gate is unchanged. The user's monthly total per currency reaches the model only when the backend sends `includes_all_subscriptions: true`, meaning these items are all the user's subscriptions; a batch or a follow-up never gets a partial sum (ADR 0014). Backend (`recommendations/RecommendationAgent`): one call per analysis run after `/v1/value/assess` and before the transaction (40 s read timeout); at most 20 items, else templates; `price_check` and `usage` sent as `null` until ADR 0014 §6 and a usage-coverage policy are decided; the backend re-checks each item (sent once, `VALIDATED`, action allowed for the stored level, text ≤ 400 characters without ids) and stores the model text with `model_version`, `prompt_version` and `agent_run_id`, else the template; one `agent_runs` row per item sent (`SUCCEEDED`, `REJECTED_BY_VALIDATOR`, `FALLBACK_USED`, `FAILED`, `TIMED_OUT`), never the text.

### 3.5 Chatbot Agent

Groq 20B initially (test 120B for complex queries). The model chooses from a **small allowlist of read-only tools**; Fortis executes each call after checking the user's authorization and returns structured results.

| Approved tool | Data returned |
|---|---|
| `get_subscriptions` | Backend-owned confirmed subscriptions for the authenticated user |
| `get_financial_summary` | Financial Analyzer results, completeness flags, currency-separated totals |
| `get_usage_summary` | Observed activity, monitoring gaps and coverage quality |
| `get_renewal_candidates` | Monitoring reminder candidates; no delivery side effect |
| `get_value_assessment` | The one authoritative policy-generated label and reasons |
| `research_plan_options` | Verified provider plans, tax/fee terms and dated sources |
| `get_recommendations` | Validated, evidence-backed options for the subscription |
| `get_pending_discoveries` | Discovery Agent proposals still waiting for the user's review (fields only, no receipt quotes). ADR 0009 |
| `get_agent_activity` | The user's latest orchestrator runs: receipt reading, analysis, price checks, news checks, Gmail scans, with status and what each was about. ADR 0009 |
| `get_subscription_news` | Recent articles Fortis found about one subscription's provider: title, site, publication date, topic, short quote. Context only, never a price or a bill fact. ADR 0018 |

Example: *“Should I keep Canva?”* → `get_value_assessment` + `get_financial_summary` + `research_plan_options` → explain the observed cost, the user's stated importance, any incomplete usage, and a verified cheaper plan **only if evidence supports it**. If no current official pricing is available, say so.

**Fori connects the agents (ADR 0009):** the chat shows Fori, the face of the agents: the tools above read every agent's stored work. Fori cannot start an agent. The backend may attach buttons to an answer by fixed rules from its tool results (check official prices, review discoveries, add a receipt); the user's tap calls the existing endpoint. The app keeps the conversation (latest one shown again; "New chat" deletes it).

**Voice is a Vapi call (ADR 0010, replaces ADR 0009's on-device voice):** Vapi turns the user's speech into text (Deepgram) and Fori's answers into speech (ElevenLabs). Vapi's assistant is a *custom LLM* whose model is Spring Boot (`POST /v1/voice/vapi/chat/completions`): every spoken question goes through the same `ChatService.ask` as a typed one (same tools, checks, limits and kept conversation). Only the last user message is taken from Vapi; the history comes from Fortis's own store. Vapi's requests are checked with a shared secret (Vapi's custom-llm credential) and a one-call voice token that the logged-in app gets from `POST /v1/voice/calls` (only its hash is stored). A call needs the `VOICE` / `CHAT` consent, because the voice goes to these processors.

**Answers:** plain text for the app (short sentences or "- " lines; no tables, headings or code). Internal ids are for tool calls only: the prompt forbids them and the AI service removes any UUID from an answer before it leaves (`chatbot.without_ids`). Asked about another person or account, the assistant says it only sees the user's own Fortis data (`chat-prompt-v4`). An answer that talks about value labels, official prices or suggestions without that turn's result of the one tool allowed to give them is refused (`UNGROUNDED_TOPIC`, ADR 0009), like an amount no tool returned.

**Controls:** no tool can search arbitrary user IDs, access the whole database or call unaudited URLs; the backend scopes every request to the logged-in user. Bounded iterations, latency and token budgets, safe retries, audit logs and a readable fallback when the provider is unavailable. Persist model, prompt, tool and policy versions so answers can be traced.

### 3.6 The orchestrator

Implemented in Spring Boot. It listens to accepted events, calls the private Python endpoints, enforces permissions, saves results transactionally, drives retries, and requests explicit user approval for any future external action.

**V1 orchestration is a workflow, not a free-running autonomous multi-agent conversation.**

**Built ([ADR 0008](docs/adr/0008-workflow-orchestrator.md), proposed):** `backend/core/.../orchestration/`. One definition of every workflow (`Workflow`, version `workflows-v1`), a record of every run and step (`workflow_runs`, `workflow_steps`, V13), and the existing outbox workers report into it.

```mermaid
flowchart LR
  subgraph RECEIPT[RECEIPT workflow]
    D[DISCOVERY<br/>job EVIDENCE_RECEIVED<br/>Discovery Agent] --> R{{USER_REVIEW<br/>user gate:<br/>confirm / reject}}
    R -- confirm --> A[ANALYSIS<br/>job ANALYSIS_REQUESTED<br/>analyzers + value policy + reminders]
    R -- reject --> X((ends: REJECTED))
    D -- not a subscription --> Y((ends: NOT_A_SUBSCRIPTION))
  end
  Upload[Receipt upload] --> D
  Gmail[GMAIL_SCAN workflow<br/>job GMAIL_SCAN_REQUESTED] -- each new email --> D
  Daily[Daily / questionnaire] --> AW[ANALYSIS workflow]
  Price[User asks official price] --> PW[PRICE_CHECK workflow<br/>job RESEARCH_LOOKUP_REQUESTED<br/>Research Agent]
  News[User asks for news / daily watch] --> NW[NEWS_CHECK workflow<br/>job NEWS_CHECK_REQUESTED<br/>Research Agent]
```

| Workflow | Steps | Trigger |
|---|---|---|
| `RECEIPT` | `DISCOVERY` → `USER_REVIEW` (gate) → `ANALYSIS` | `UPLOAD`, `GMAIL` |
| `ANALYSIS` | `ANALYSIS` | `DAILY`, `QUESTIONNAIRE` |
| `PRICE_CHECK` | `RESEARCH_LOOKUP` | `USER`, `WATCH` (daily official price watch, ADR 0016). A lookup of the reserved key `vat` is the billing country's VAT check (ADR 0017) |
| `NEWS_CHECK` | `NEWS_LOOKUP` | `USER`, `WATCH` (daily news watch, ADR 0018) |
| `GMAIL_SCAN` | `GMAIL_SCAN` | `INITIAL`, `MANUAL` |

Rules:

- A job step's outbox event type is fixed in the definition; the orchestrator refuses any other.
- **No two jobs are chained automatically in V1.** A job is first or right after a user gate, so every hand-off happens inside an existing business transaction (receipt saved, discovery confirmed), together with the run record and the next outbox event.
- Workers keep their retries. They report `started` / `succeeded` / `endedWorkflow` / `retrying` / `failed` through `JobReports`, found by the outbox idempotency key. Reports never throw, and late or duplicate reports are ignored.
- Each change locks the run row.
- Only ids and safe codes are stored.

Runs are shown to the user by `GET /v1/workflows` (§11.1). Finished runs are deleted after 30 days. `REMINDER_DUE` joins when its delivery worker exists. Automatic chaining (e.g. analysis → Recommendation Agent) needs a job factory and `workflows-v2`.

**Planned agent chains: handoff contracts only, not implemented ([ADR 0014](docs/adr/0014-agent-chain-handoff-contracts.md), proposed).** ADR 0014 states, for each planned chain, the trigger, the steps, the Python inputs and guarantees, the failure and fallback behaviour, and which side owns what:
- A: upcoming renewal → official price check;
- B: price check done → new recommendation;
- C: new usage → new recommendation.

Running a chain (triggers, idempotency, retries, caps, loop prevention, run records) stays in this Spring Boot orchestrator. There is no Python orchestrator. B needs the Recommendation Agent's Spring Boot integration and a shared rounding rule for `price_check` (ADR 0014 §6). C needs an approved usage-coverage policy.

---

## 4. Data Sources and Scope

| Data source | What we can attempt to obtain | Stage | Major limitation |
|---|---|---|---|
| Test/synthetic receipts | Controlled receipt records for integration tests | First working demo | Not proof of real-world extraction quality |
| Receipt-forwarding address | Incoming future invoices/receipts | Backend alias lifecycle, consent checks, bounded signed canonical-text webhook implemented; disabled by default | Must provision inbound mail routing and a trusted provider adapter; verify end to end before enabling; attachment support is not implemented |
| Gmail OAuth | Authorized subscription-related email candidates | MVP conditional | Restricted-scope approval and security review may apply |
| Outlook / Microsoft Graph | User-requested search of subscription-related Inbox mail | Conditional; manual-only | Delegated `Mail.Read` is mailbox-wide; tenant policy may require admin consent |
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

Suggested `com.fortis` packages/modules (names are design defaults). The repository folder is `backend/core/`.

```text
backend/core/
  src/main/java/com/fortis/
    FortisApplication.java
    common/                 # IDs, errors, clocks, events, money, audit context
    identity/               # auth/session/security principals
    users/                  # user profile, timezone, locale, currency
    consent/                # consent grants, revocations, policy version
    connections/            # Gmail/Outlook OAuth, forwarding, scan runs, message refs, sync cursor
    ingestion/              # inbound evidence APIs, adapters, validation, idempotency
    discovery/              # discovery candidates, user confirm/correct/reject
    merchants/              # canonical merchant aliases / apps / service identity map
    subscriptions/          # lifecycle state, evidence-linked subscriptions, charges
    usage/                  # daily usage observations, coverage, device records
    questionnaire/          # importance/satisfaction/affordability answers + history
    analysis/               # calls Python analysis + value policy; stores runs, results, assessments
    research/               # stores research findings with provenance and expiry
    recommendations/        # stores validated recommendations, feedback
    chat/                   # chat sessions/messages, user-scoped tool execution
    reminders/              # reminder records from monitoring candidates
    notifications/          # outbox, push/email delivery, scheduling, dedupe
    orchestration/          # workflow definitions, run/step record, job reports, /v1/workflows (exists, ADR 0008)
    privacy/                # export, source disconnect, deletion/retention
    observability/          # safe traces, metrics, and audit logs
  src/main/resources/db/migration/
  src/test/
```

Financial, usage and monitoring **calculations** happen in Python (§3, ADR 0003); the Java modules own the **data**, ownership checks and the workflow around them.

**Use Spring Security authorization at both controller and service/repository boundaries.** The `user_id` for data access comes from the verified principal or a validated device connection — **never** from a request field or LLM text. Isolate each logical module using clear application services and events; Spring Modulith is an option, not a requirement for the first slice.

### Key backend events (proposed)

- `EvidenceReceived`
- `EvidenceValidated`
- `DiscoveryCandidateProposed`
- `DiscoveryCandidateConfirmed` / `DiscoveryCandidateRejected`
- `SubscriptionReconciled`
- `UsageSummaryAccepted`
- `QuestionnaireAnswered`
- `AnalysisCompleted`
- `ValueAssessed`
- `ResearchFindingRecorded`
- `RecommendationDrafted`
- `RenewalReminderDue`
- `ConsentRevoked`

Events must carry stable IDs and versions for **idempotency**. External side effects (emails, push) are driven by a reliable outbox/worker so retries do not produce duplicate notices.

---

## 6. PostgreSQL Data Model

The following is a **proposed relational schema**, not a claim that migrations already exist. PostgreSQL sits behind Spring Boot: the backend owns persistence and access control; the Python service returns structured results and **never connects to the production database**. Every user-owned table must enforce tenant ownership. Names and types must be reconciled with existing migrations (`database/migrations`, PR #400) before new migrations are written.

### 6.1 Identity, sources and subscriptions

| Table | Essential fields | Purpose / key relation |
|---|---|---|
| `users` | id, identity reference, locale, timezone, default_currency, preferences_version, created_at | Owned identity; parent of all user-scoped data |
| `devices` | id, user_id, platform, public_key, last_seen_at, revoked_at | Device-scoped usage credentials |
| `consents` | id, user_id, source_type, purpose, scope_json, policy_version, granted_at, revoked_at | Consent purpose, scope, timestamp and revocation |
| `connections` | id, user_id, provider, provider_account_id, encrypted_token_ref, scopes, expires_at, status, sync_cursor, last_sync_at | OAuth metadata (email connections). Tokens live in secret storage, **not** plaintext in the database |
| `connection_secrets` | id, user_id, key_version, nonce, ciphertext | V1 token vault (ADR 0006): AES-256-GCM ciphertext; the key is outside the database. Referenced by `connections.encrypted_token_ref` |
| `oauth_states` | state_sha256, user_id, provider, code_verifier, oidc_nonce nullable, return_uri, expires_at | Pending provider sign-ins: single use, 10 minutes; Microsoft state also binds the ID token nonce |
| `email_scan_runs` | id, connection_id, cursor, started_at, completed_at, status, error_code | Manual/initial scan history and incremental sync |
| `email_message_refs` | id, user_id, connection_id, provider_message_id, received_at, content_hash, processed_at | Deduplication and minimal evidence metadata — **not** an inbox archive |
| `merchants` | id, normalized_name, aliases, known_app_package_ids, category | Canonical merchant catalog |
| `subscriptions` | id, user_id, merchant_id, plan, amount `NUMERIC`, currency, billing_cycle, next_renewal, state, last_verified_at, created_at | **Confirmed** canonical subscription; `UNIQUE (user_id, id)` for scoped FK targets |
| `subscription_charges` | id, subscription_id, amount `NUMERIC`, currency, charged_at, billing_cycle, evidence_id | Actual billed amounts — separates what the user paid from the public price |
| `evidence` | id, user_id, subscription_id nullable, connection_id nullable, source_type, external_id_hash, event_type, captured_at, document_quality, evidence_ref, extraction_version, status, retention_until | Origin of every claim/extraction; store minimal content, redact when possible |
| `usage_daily` | id, user_id, device_id, merchant_id or service_id, day, observed_seconds, source, coverage, quality, event_id | Observed usage; **verified zero and missing must be distinct** |
| `service_identity_map` | id, user_id, service_id, subscription_id, mapping_source, status | Explicit mapping between usage/app IDs and canonical subscription IDs |

### 6.2 AI, analysis, research and recommendations

| Table | Essential fields | Purpose / key relation |
|---|---|---|
| `discovery_candidates` | id, user_id, message_ref_id / evidence_id, proposed_fields_json, quality, review_status, reviewed_at | LLM proposals kept **separate** from confirmed subscriptions; user approval required |
| `questionnaire_responses` | id, user_id, subscription_id, importance (1–5), satisfaction (1–5), affordability, replaceability, purpose/household use, notes, updated_at | Typed user answers with revision history |
| `user_preferences` | user_id, declared_interests, optional context, preference_version, updated_at | Interests for new-service matching |
| `analysis_runs` | id, user_id, request_id, as_of, time_zone, run_status, component_versions, created_at | Coordinator provenance and execution status |
| `analysis_results` | id, analysis_run_id, subscription_id, component, structured_result_json, completeness | Snapshot of versioned deterministic analysis |
| `value_assessments` | id, user_id, subscription_id, level, evidence_quality, usage_missing, policy_version, reasons_json, assessed_at | **One stable label** read by both the dashboard and the Chatbot |
| `service_catalog` | id, merchant_id, category, supported_regions, descriptions, source, verified_at, availability_status | Curated services for Explore / alternatives |
| `research_findings` | id, provider, plan, country, currency, claim_type, claim_json, source_url, retrieved_at, verified_at, expires_at, status, lookup_id | Price/tax/alternative facts with provenance and freshness (replaces the earlier `service_prices`). Price-check rows: `VERIFIED` or `PENDING_VERIFICATION`; `claim_json` keeps the quote, official flag and domain-list version |
| `research_lookups` | id, provider, provider_name, country, status, requested_by, requested_at, completed_at, findings_count, verified_count, domains_version, error_code | One price-check run (V12). Global, not user-owned (`requested_by` SET NULL on erasure); at most one `QUEUED` per provider + country |
| `news_checks` | id, provider, provider_name, country, status, requested_by, requested_at, completed_at, item_count, sources_version, error_code | One news check run (V22, ADR 0018). Global, not user-owned; one queued per provider + country |
| `news_items` | id, check_id, provider, country, title, url, source_domain, official, published_on, topic, quote, retrieved_at | Articles found by a news check: context only, **no amount column**; removed with their check after 180 days |
| `recommendations` | id, user_id, subscription_id, assessment_id, action, explanation, evidence_refs_json, model_version, prompt_version, status, created_at | Auditable suggestion — **never** a payment/cancellation action |
| `recommendation_feedback` | id, user_id, recommendation_id, helpfulness, correction, user_reported_action, created_at | User judgment and corrections |
| `agent_runs` | id, user_id, agent_role, request_id, model_id, prompt_version, tool_names_json, status, latency_ms, created_at | Operations and audit; avoid storing full private prompts |
| `chat_sessions` / `chat_messages` | id, user_id, session_id, role, minimal_content_ref, created_at | User-scoped conversation with retention and deletion rules |

### 6.3 Workflow

| Table | Essential fields | Purpose |
|---|---|---|
| `reminders` | id, user_id, subscription_id, kind, target_date, lead_days, state | Logical reminder occurrence |
| `outbox_events` | id, event_type, aggregate_id, payload, created_at, retry_count, processed_at, error_status, available_at, claim_token | Transactional outbox for notifications and other side effects. A worker's claim token fences completion/retry writes to its current, unexpired lease; sequential receipt processing claims one event at a time |
| `workflow_runs` | id, user_id, workflow, definition_version, subject_id, trigger, status, current_step, outcome, started_at, updated_at, finished_at | One orchestrator run (V13, ADR 0008); finished runs deleted after 30 days |
| `workflow_steps` | id, run_id, position, step, kind, status, job_key, attempts, error_code, outcome, started_at, finished_at | Every step of a run; `job_key` = the outbox idempotency key of the job doing it |
| `notifications` | id, user_id, type, due_at, sent_at, dedup_key, delivery_status, read_at | Delivery record and user inbox read state |
| `action_approvals` | id, user_id, action_type, target_id, approval_at, status, outcome | Explicit user approval for any future external action |

**Removed with the MLP (ADR 0004):** `subscription_features` and `classification_predictions`. Drop them from migrations that have not been applied anywhere yet.

### 6.4 Keys, uniqueness and integrity

| Constraint / index | Design |
|---|---|
| Subscription ownership | FK `subscriptions.user_id → users.id`; plus backend authorization and user-scoped queries |
| Email message dedup | `UNIQUE (connection_id, provider_message_id)`; a reconnect to the same Outlook mailbox reactivates its existing connection row and retains message references |
| Analysis request idempotency | `UNIQUE (user_id, request_id)` — safe repeated client requests without duplicated work |
| Usage event dedup | `UNIQUE (source_id, event_id)` within an authorized user/source scope |
| Reminder identity | `UNIQUE (user_id, subscription_id, kind, target_date, lead_days)` — do not rely only on a versioned string key |
| Evidence integrity | FK from discovery candidates, recommendations and charges to evidence where available; retention controls |
| Performance indexes | `(user_id, subscription_id)`; `(user_id, created_at)`; `(provider, plan, country, retrieved_at)` |

**Exactly-once caveat:** insert the reminder record and its outbox event in **one transaction**; the unique constraint prevents duplicate rows for the same logical reminder. Delivery workers may retry and external push/email providers may still deliver duplicates after failures, so claim **at-least-once processing with best-effort deduplication**, not end-to-end exactly-once delivery.

### Schema rules

- All user-owned records carry `user_id` or link through a row whose ownership is verified; enforce ownership on every read/write. Prefer composite keys or scoped queries for cross-table operations.
- Use `NUMERIC`/Java `BigDecimal` for money and ISO 4217 currency codes; no floating-point money columns. Do not merge currencies without an approved FX policy.
- Store **original** price, currency and frequency. Monthly equivalents are derived/traceable.
- Research findings are tied to an exact provider, plan, country and retrieval time. Historical findings never overwrite actual user charges.
- Use UTC instants for event/audit timestamps; store user timezone and source-local billing dates separately when required.
- Store distinct `null`/`UNKNOWN` and **verified zero** activity values.
- Retain raw source material only when necessary, under a documented retention window, secure storage and deletion mechanism.
- Every value assessment links to a **policy version** and its inputs; every recommendation and chat answer links to **model, prompt, tool and policy versions** and source evidence.
- No assessment or recommendation may move a subscription's lifecycle state to “cancelled” or “paid.”

### Subscription states (suggested)

`UNKNOWN`, `POSSIBLE`, `LIKELY`, `CONFIRMED_BILLING`, `TRIAL`, `PAYMENT_FAILED`, `PAUSED`, `CANCELLATION_REQUESTED`, `CANCELLED_CONFIRMED`, `EXPIRED`.

**State transitions require appropriate evidence.** A receipt alone generally supports a billing **claim**; the exact `CONFIRMED_BILLING` meaning must be documented as verification of billing documentation, not automatic proof of settled payment. A user pressing “I cancelled” should be recorded as *user reported* until corroborated where possible.

---

## 7. Shared Data Contract — Freeze in Week 1

The **connector work** produces evidence with provenance. The **backend** validates, canonicalizes, and sends typed subscription/usage snapshots to the Python service. The **AI service** consumes only these *versioned* requests. Never connect raw Gmail payloads directly to analysis or recommendation pipelines.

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
  participant A as Discovery Agent
  participant P as Python analyzers + value policy
  participant RS as Research Agent
  participant R as Recommendation Agent
  participant M as Mobile app

  U->>B: Connect Gmail / forward / upload receipt
  B->>B: Check consent, authenticity, ownership, idempotency
  B->>DB: Store protected evidence reference
  B->>A: Sanitized extraction request
  A-->>B: Typed candidate + source spans + nulls
  B->>DB: Store discovery candidate (PENDING_USER_REVIEW)
  M->>B: User confirms / corrects candidate
  B->>DB: Create or update canonical subscription
  B->>P: Run analysis + value assessment (typed, authorized data)
  P-->>B: Versioned results + value level / INSUFFICIENT_EVIDENCE
  B->>RS: Research official plan prices (provider, plan, country)
  RS-->>B: Sourced, dated findings
  B->>R: Generate recommendation (approved inputs only)
  R-->>B: Validated proposal + evidence references
  B->>DB: Persist results, assessment, findings, recommendation, audit
  M->>B: GET subscriptions / recommendations
  B-->>M: Evidence-backed cards + uncertainties
```

**Error behavior:** duplicate receipt => no duplicate subscription/alert; bad receipt => mark invalid/needs review; AI timeout => queue retry and preserve existing data; insufficient evidence => `INSUFFICIENT_EVIDENCE`, never a forced low label; no verified price => say so, no alternative claim; revoked consent => stop intake and apply retention/deletion policy.

### 8.2 Android daily usage event

1. User opts into the selected-app usage feature and grants Android's special usage access in OS Settings.
2. Native Kotlin module reads approved package-level usage statistics; locally aggregates by day and excludes irrelevant records as well as possible.
3. App sends **selected app IDs, dates, aggregated activity, event ID, and coverage metadata** over authenticated HTTPS; avoid raw unrelated activity streams.
4. Backend validates device ownership, consent, data schema, time window and deduplication.
5. The backend stores the summaries; the Usage Analyzer and value assessment are re-run only when useful.
6. If coverage remains partial, recommendations **must still explain the limitation**.
7. Revocation immediately prevents new collection, and deletion/retention rules apply to stored history.

**Android integration requires a native development build.** The first MVP must work without this feature.

### 8.3 Upcoming renewal

- Monitoring Engine checks *supported* renewal dates and the user's alert preferences (example: configurable 7-day window).
- Queue unique reminder keyed on user, subscription, renewal occurrence, alert type.
- Do not send an alert if date is unknown or stale in a manner implying certainty.
- On price change, compare two verified like-for-like bills; preserve currency, billing period and old price.
- **Official price watch — built ([ADR 0016](docs/adr/0016-official-price-watch.md), proposed).**
  - This is separate from the user's own bill: it tracks the provider's listed price.
  - A daily scheduler starts the `PRICE_CHECK` workflow (trigger `WATCH`) for each subscribed provider whose official prices are more than 7 days old. It starts at most 20 a day, longest-unchecked first, and never counts against a user's limit.
  - After every lookup with verified prices, `PriceChanges` compares like for like with earlier checks (deterministic; same plan, currency and cycle; one certain amount each).
  - A check with no verified price for a provider that had some before is retried the next day.
  - Users on the changed plan get one in-app `PRICE_CHANGE` notice. It shows both prices, the source and both check dates, and says the user's own bill may differ.
  - The same daily run (and a user's price check) also starts the billing country's VAT check when due: monthly, or the next day after an empty answer if a rate was verified before (ADR 0017).
- **Provider news — built ([ADR 0018](docs/adr/0018-provider-news.md), proposed).** Context, never a billing fact.
  - A daily scheduler starts the `NEWS_CHECK` workflow (trigger `WATCH`) for each subscribed provider whose news is more than 7 days old: at most 5 a day, longest-unchecked first, never counted against a user's limit. A user can also start one from the subscription screen (5 new checks per user per hour; a check within 3 days is reused).
  - Articles published in the last 90 days are shown, newest first, with site and date; a failed check never hides articles already found. There is no news notification in V1.
  - When the model's daily budget is used up, the AI service answers HTTP 429 `LLM_DAILY_LIMIT` with `Retry-After`. Price, VAT and news jobs then wait that long (5 min–6 h) without counting a failed attempt, and give up only after 24 hours (ADR 0018, decision 8).

### 8.4 New-subscription/alternative discovery

1. User optionally declares categories/interests, budget, and region.
2. Catalog matcher finds eligible providers/plans and filters by region, catalog verification date and available evidence.
3. The Research Agent fetches current official prices for the matched plans; unverified or stale prices are not used.
4. Simple transparent ranking uses declared fit, price when comparable, and constraints.
5. Recommendation Agent writes a **grounded explanation**; it cannot invent live prices or call a service “cheapest” without proper comparison.
6. User opens provider information and decides independently; no purchase action is implied.

### 8.5 Chat question

1. User asks a question in the app; the app sends it to Spring Boot.
2. Spring Boot calls `POST /v1/chat/respond` with the scoped conversation and the allowed tools.
3. The Chatbot Agent requests tools (e.g. `get_value_assessment`); Spring Boot executes them **for the logged-in user only** and returns structured results.
4. The answer cites the tool facts. It repeats the stored value assessment; it never invents a second one. If data is missing, it says so.
5. Spring Boot stores the message with retention rules and an `agent_runs` audit row.

---

## 9. Value Assessment Policy (replaces the neural network)

The custom MLP classifier from the earlier design was **removed** ([ADR 0004](docs/adr/0004-four-agents-groq-value-policy.md)). A dashboard label must be reproducible and testable, and there is no approved labeled dataset to train or evaluate a model. The label now comes from a transparent, tested, **versioned Python policy**.

### 9.1 Inputs

- **Financial Analyzer** outputs (cost, monthly equivalent, completeness).
- **Usage Analyzer** outputs with their **coverage**. No observed usage is **not** zero usage.
- **Questionnaire** answers per subscription: importance (1–5), satisfaction (1–5), affordability, difficulty replacing the service, purpose/household use, optional notes.

### 9.2 Outputs

| `value_level` | Meaning |
|---|---|
| `HIGH` | Strong demonstrated personal value relative to cost and needs under the approved rubric |
| `MODERATE` | Mixed evidence; useful but potentially worth reviewing |
| `LOW` | Limited value under the approved criteria; recommend **review**, never automatic cancellation |
| `INSUFFICIENT_EVIDENCE` | Not enough reliable data for a responsible category |

Every assessment also returns `evidence_quality` (`COMPLETE` / `PARTIAL` / `INSUFFICIENT`), `policy_version`, the observed inputs and reason codes. **Ratings are product-policy classifications, not calibrated scientific probabilities.**

### 9.3 Missing usage

- If usage is missing but a meaningful questionnaire and cost information exist, produce a **provisional** label from the remaining factors and record `usage_missing = true`.
- If too little information exists, return `INSUFFICIENT_EVIDENCE`. Never substitute zero or create false certainty.

### 9.4 Rules

- The rubric (weights/thresholds) is an open decision (§20) and must be approved by the team before it is shown to users.
- The policy is pure, deterministic code with unit tests for every level, the missing-usage path and the insufficient-evidence fallback.
- An LLM may flag an assessment for human review; it can never change the stored label.
- Revisit a learned model only if real, consented, labeled data exists **and** it measurably beats this policy; that would require a new ADR.

---

## 10. Recommendations: deterministic gates and the Recommendation Agent

**Deterministic code owns the facts and the gates:** the value assessment (§9), financial and usage results, renewal/trial state, verified research findings, user priorities and the safety validators. **The Recommendation Agent (LLM)** proposes one of the allowed actions with an explanation. Validators then reject any proposal whose claims are not backed by evidence (for example, naming a cheaper plan without a verified research finding). If the LLM is unavailable, use deterministic templates.

**Recommendation actions** (LLM-proposed, validator-checked, user-controlled):

- `KEEP`
- `REVIEW`
- `DOWNGRADE`
- `COMPARE_ALTERNATIVE`
- `CONSIDER_CANCELLATION`

**Deterministic notices** (generated by rules, no LLM needed):

- `POTENTIAL_DUPLICATE`
- `PRICE_INCREASE_NOTICE`
- `TRIAL_ENDING_SOON`
- `RENEWAL_SOON`
- `NEW_SERVICE_MATCH`
- `INSUFFICIENT_COVERAGE`

The agent never upgrades evidence strength, makes purchases, cancels subscriptions or overrides the value policy. Distinguish **potential savings** from **achieved savings**: only label savings as realized after a verified future billing reduction or clearly specified measured change.

---

## 11. API Contracts

All public paths below are **proposed `/v1` endpoints**. Use a published OpenAPI schema and shared types; maintain backwards-compatible contract versions.

### 11.1 Mobile-facing Spring Boot API

| Method + path | Purpose |
|---|---|
| `POST /v1/auth/...` | Auth/session flow selected by backend team |
| `GET /v1/me` | Own profile, locale, timezone, currency |
| `PUT /v1/me/preferences` | User-declared interests and optional context |
| `POST /v1/consents` | Grant explicit source/purpose consent; only for the current consent text (`policy_version`), else 409. Same terms again = no change; new terms revoke the old consent |
| `DELETE /v1/consents/{id}` | Revoke consent (row kept as history; repeat = no change) |
| `GET /v1/consents` | Current consent-text version + the user's consents, active and revoked |
| `POST /v1/connections/email/start` | Begin approved Gmail OAuth connection. Body `{returnUri}` (an allowlisted app link) → `{authorizationUrl}`. Needs Gmail-scoped `EMAIL_RECEIPT` + `DISCOVERY` consent (else 403 `consent-required`); 400 for another return address; 503 `gmail-unavailable` when the flag is off or not configured |
| `GET /v1/connections/email/callback` | OAuth callback handled securely: no Fortis login, the single-use state names the user. 302 back to the app with `?gmail=connected\|denied\|failed`; 400 page for an unknown/expired/used state. Tokens never leave the backend |
| `POST /v1/connections/outlook/start` | Begin Outlook mailbox OAuth, not Fortis sign-in. Body `{returnUri}` → `{authorizationUrl}`. Needs Outlook-scoped `EMAIL_RECEIPT` + `DISCOVERY` consent; 400 for another return address; 503 `outlook-unavailable` if disabled or not configured |
| `GET /v1/connections/outlook/callback` | Microsoft callback; 302 to the app with `?outlook=connected\|denied\|failed\|admin_required`; unknown/expired/used state gets a 400 page. Tokens never leave the backend |
| `GET /v1/connections` | `{gmailAvailable, outlookAvailable, connections}`: provider, safe account label, status (ACTIVE / ERROR = reconnect / REVOKED), scopes and last scan (status, messages, receipts, error code). No token or token reference |
| `DELETE /v1/connections/{id}` | Disconnect this user's connector and delete its local secret; Google revocation is best effort. Microsoft delegated token is removed locally; the user may also need to revoke the app in Microsoft settings. Row remains REVOKED; 404 for another user's ID |
| `POST /v1/evidence/receipts` | Authenticated user receipt upload/structured test intake. Needs an active `DOCUMENT_UPLOAD` + `DISCOVERY` consent, else 403 `consent-required` naming the consent and text version (nothing stored); the Discovery worker re-checks it before the text reaches the AI |
| `GET /v1/connections/forwarding` | Own forwarding state: `{available, enabled, address}`. `address` is returned only while the user has active `EMAIL_RECEIPT` + `DISCOVERY` consent scoped to `FORWARDING`; `available` is false until the backend domain and webhook secret are configured |
| `POST /v1/connections/forwarding` / `DELETE` | Create or revoke the user's opaque forwarding alias. Requires the matching forwarding consent; deletion revokes both the alias and consent |
| `POST /v1/webhooks/forwarded-email` | Provider-adapter endpoint, unauthenticated except for timestamped HMAC-SHA256 headers. Signs `<unix-seconds>.<raw-body>` with `FORTIS_FORWARDING_WEBHOOK_SECRET`; accepts canonical `{messageId, recipient, text}` only, with bounded text and a five-minute signature window. Inbound provider adapter, domain routing and attachment support remain deployment work |
| `GET /v1/subscriptions` | Canonical subscription list with evidence quality |
| `GET /v1/subscriptions/{id}` | Own subscription details |
| `GET /v1/subscriptions/{id}/evidence` | Redacted supporting evidence refs |
| `GET /v1/subscriptions/{id}/usage` | **Built (ADR 0011).** Last 30 completed days of selected Android app activity, per-device coverage and overlap limits. Missing data stays unknown; current consent/device state is separate from historical coverage |
| `GET /v1/subscriptions/{id}/value-assessment` | Value level, evidence quality, reasons, policy version |
| `GET /v1/subscriptions/overlaps` | **Built.** Subscriptions that *may* do the same job: several plans of one service (`SAME_SERVICE`) or different services in one category (`SAME_JOB`), from the fixed, versioned list `service-categories-v1` (music, video, cloud storage, AI assistants; partial bundles left out). Cost together per currency, never converted; `totalComplete=false` when an amount is unknown. The daily ANALYSIS step adds one in-app `POTENTIAL_DUPLICATE` notice per new group (never pushed in V1, never advice to cancel); Fori reads the same groups from `get_financial_summary` |
| `GET /v1/subscriptions/{id}/questionnaire` / `PUT` | Read / save the user's questionnaire answers |
| `GET /v1/workflows?limit=20` | The user's latest orchestrator runs (limit 1–50), newest first, each with its steps: `{id, workflow, definitionVersion, subjectId, trigger, status, currentStep, outcome, startedAt, updatedAt, finishedAt, steps[{step, kind, status, attempts, errorCode, outcome, startedAt, finishedAt}]}`. Ids and codes only (ADR 0008) |
| `GET /v1/workflows/{id}` | One run with its steps; 404 if it is not the user's |
| `GET /v1/subscriptions/{id}/price-check` | Official price check for the subscription's provider (ADR 0007): `{status: NOT_CHECKED/CHECKING/DONE/EXPIRED/FAILED/NOT_SUPPORTED, provider, country, checkedAt, expiresAt, officialPrices[] (verified only, with source URL/domain, date and matchesYourPlan), unverifiedFindings (count only), comparison, domainsVersion, latestChange, countryVat}`. `latestChange` is the user's last official price change notice for this subscription (90 days; ADR 0016) or null. `countryVat` is `{country, ratePercent, rateKind (STANDARD/DIGITAL_SERVICES), appliesTo, sourceUrl, sourceDomain, checkedAt, domainsVersion}` (verified on the tax authority's own site; ADR 0017) or null. 404 if not the user's |
| `POST /v1/subscriptions/{id}/price-check` | Start (or join) a check → 202 with the same view. Reuses a queued or fresh answer for the same provider + country; 10 new lookups per user per hour (429). Also queues the country's VAT check when due (not counted in that limit) |
| `GET /v1/subscriptions/{id}/news` | Recent news about the subscription's provider (ADR 0018): `{status: NOT_CHECKED/CHECKING/WAITING/DONE/FAILED/NOT_SUPPORTED, provider, country, checkedAt, items: [{title, url, sourceDomain, official, publishedOn, topic, quote}], sourcesVersion}`. Context only; 404 if not the user's subscription |
| `POST /v1/subscriptions/{id}/news` | Start (or join) a news check → 202 with the same view. Reuses a queued check or one answered within 3 days for the same provider + country; 5 new checks per user per hour (429) |
| `POST /v1/connections/email/scan` | Start an approved Gmail scan → 202 `{connectionId}`; at most one pending scan per connection; 404 without an active connection |
| `POST /v1/connections/outlook/scan` | Queue an explicit Outlook Inbox scan → 202 `{connectionId}`; no scan at connect and no scheduled scans; requires active Outlook consent and connection |
| `GET /v1/discoveries` | Proposed subscriptions waiting for review |
| `POST /v1/discoveries/{id}/confirm` / `reject` | User confirms, corrects or rejects a discovery |
| `POST /v1/chat/messages` | Ask the chatbot; answer cites user-scoped tool facts. Body `{sessionId?, message ≤ 2000}` → `{sessionId, messageId, answer, toolsUsed, fallback, actions}`. Tools offered now: `get_subscriptions`, `get_renewal_candidates`, `get_value_assessment` (draft labels withheld), `get_recommendations`, `get_financial_summary` (exact monthly/yearly totals per currency, never converted, plus what could not be counted: the model never adds amounts itself), `research_plan_options` (verified official prices only, with source and date, plus the backend's comparison with the user's price; reads stored checks and never starts one), `get_pending_discoveries` (Discovery Agent proposals waiting for review, without receipt quotes) and `get_agent_activity` (the user's last 10 workflow runs, ADR 0009); `get_usage_summary` (ADR 0011) reads deterministic observed usage and coverage for an owned subscription. `actions` (ADR 0009): buttons chosen by fixed rules from the tool results, never by the model: `CHECK_OFFICIAL_PRICE`, `REVIEW_DISCOVERIES`, `ADD_RECEIPT`; only the user's tap starts anything. ≤ 3 tool rounds, 20 s per step, 45 s total, 30 questions/hour (429); fixed fallback answer (`fallback: true`) when the agent is down, slow, loops or its answer fails the checks. 404 for another user's or an expired session. Conversations deleted 30 days after the last message (§20 default); `agent_runs` keeps versions, tools and references only |
| `GET /v1/chat/sessions/latest` | **Built (ADR 0009).** The latest unexpired conversation to show again: `{sessionId, retentionUntil, messages[{id, role USER/ASSISTANT, text, toolsUsed, fallback, createdAt}]}` (last 100, oldest first); `{sessionId: null, messages: []}` when none |
| `DELETE /v1/chat/sessions/{id}` | **Built (ADR 0009).** "New chat": deletes the conversation and its messages now; 204, or 404 if it is not the user's. `agent_runs` rows stay (no text) |
| `POST /v1/voice/calls` | **Built (ADR 0010).** Start a Vapi voice call with Fori. Body `{sessionId?, language en/fr/ar}` → 201 `{voiceToken, expiresAt}` (15 min, one Vapi call; only the SHA-256 hash is stored). 403 without the `VOICE`/`CHAT` consent, 404 for another user's or an expired conversation, 429 after 10 calls/hour, 503 when voice is off |
| `POST /v1/voice/vapi/chat/completions` | **Built (ADR 0010).** Not for the app: Vapi's custom-LLM endpoint. Own security chain; `Authorization: Bearer <VAPI_CUSTOM_LLM_SECRET>` (else 401) and the voice token in the assistant metadata (else a fixed spoken refusal). Answers OpenAI `chat.completion.chunk` Server-Sent Events: "one moment", then Fori's answer as speakable text, then `[DONE]` |
| `GET /v1/recommendations` | Drafted user-facing suggestions |
| `POST /v1/recommendations/{id}/feedback` | User judgment and corrections (helpfulness 1–5, corrected value level, reported action, comments). 201; 400 if empty/invalid; 404 if not the user's or never shown (DRAFT). Each call adds a row; stored as a signal only — never changes the policy label, the recommendation or the subscription |
| `GET /v1/explore/services` | Supported catalog matches, freshness and filters. Filters: `category`, `country` (ISO-2), `q` (name/alias), `lang`, `page`, `size` ≤ 50. UNAVAILABLE entries hidden; declared interests first; `stale` when `verified_at` is older than `fortis.catalog.stale-after` (default 90 days, §20 default). Prices only with a `country`, and only VERIFIED + OFFICIAL_PROVIDER + unexpired `PLAN_PRICE` findings, each with its source URL and dates |
| `GET /v1/notifications?limit=50` | Own in-app alerts, newest due first, including `readAt`; limit is clamped to 1–100 |
| `POST /v1/notifications/{id}/read` / `POST /v1/notifications/read-all` | Mark one owned alert or all of the user's unread alerts as read |
| `GET /v1/reminder-preferences` / `PUT /v1/reminder-preferences` | Read or set the user's renewal lead time (1, 3, or 7 days); the temporary default is 7 days |
| `GET /v1/notifications/push-status` | Whether this user has both active `PUSH_NOTIFICATION` / `NOTIFICATIONS` consent scoped to `EXPO` and an active device token |
| `PUT /v1/notifications/push-token` / `DELETE /v1/notifications/push-token` | Register an Expo token only after consent, or revoke all of this user's active tokens and push consent. The OS permission is managed by the mobile app |
| `POST /v1/devices/register` | **Built (ADR 0011).** Android selected-app registration with owned subscription mappings, immutable timezone and monitoring start. Returns a device token once; only its hash persists |
| `GET /v1/devices` | **Built (ADR 0011).** Own devices and revocation state; no credentials |
| `POST /v1/usage/daily` | **Built (ADR 0011).** Atomic daily aggregate upload with normal login plus `X-Fortis-Device-Token`, active scoped consent, completed-day bounds and idempotency checks |
| `DELETE /v1/devices/{id}` | **Built (ADR 0011).** Revoke an owned device; stop intake, retain historical activity until account deletion |
| `GET /v1/privacy/export` | User data export: one JSON document, format `fortis-export-v1` (profile, preferences, consents, connections, forwarding aliases, reminder preferences, devices, subscriptions, charges, receipts with their text, discoveries, usage, questionnaires, value assessments, recommendations, feedback, reminders, notifications including read state, chat messages). Leaves out secrets and internal references (token refs, push tokens, device keys, hashes, idempotency keys, OIDC subject) and anything the app withholds (value levels and recommendations from a policy version the team has not approved). `Cache-Control: no-store` |
| `POST /v1/privacy/delete-request` | Erase the account and all its data at once (§20 default: immediate, no tombstone; the users row cascades to every user-owned table, and the user's queued outbox jobs are deleted). Body `{"confirm": "DELETE_ALL_MY_DATA"}`, else 400. 200 `{erasedAt, retained}`: `retained` names what Fortis cannot erase itself (`AI_PROVIDER_COPIES`: receipt text already sent to the AI provider follows that provider's retention). A later sign-in starts a new empty account |

Do not let a public `POST /v1/subscriptions` silently masquerade as automatic evidence-backed discovery: manual corrections/candidates require their own status and provenance.

### 11.2 Private Spring Boot → Python endpoints

Spring Boot is the public application boundary; the Python FastAPI service is internal only. Agree on stable JSON contracts before implementation: Pydantic models in Python, generated or maintained Java DTOs in the backend.

| Endpoint (proposed) | Caller / result |
|---|---|
| `POST /v1/analysis/run` | Backend supplies authorized typed data → versioned analysis result. The existing `run_analysis()` is the core |
| `POST /v1/discovery/extract` | Sanitized email + metadata → validated extraction candidate; no persistence |
| `POST /v1/value/assess` | Financial/usage outputs + questionnaire → value level, evidence quality, reasons |
| `POST /v1/research/lookup` | **Built (ADR 0007).** `{schema_version, request_id, provider, plan?, country}` → `{status: COMPLETED/NO_FINDINGS/PROVIDER_NOT_SUPPORTED, findings[{plan, amount, currency, billing_cycle, tax_treatment, source_url, source_domain, official, verified, quote}], domains_version, searches, dropped, agent}`. 503 with `SEARCH_UNAVAILABLE` / `LLM_CALL_FAILED` / `LLM_RATE_LIMITED` / `LLM_INVALID_OUTPUT` / `LOOKUP_DEADLINE_EXCEEDED` (retry later; ADR 0014); 422 for a bad request. The backend sends provider + country only. Examples: `docs/contracts/ai-api-v1/research-lookup/` |
| `POST /v1/recommendations/generate` | **Built, Python side (ADR 0012).** `{schema_version, request_id, as_of, includes_all_subscriptions? (strict boolean, default false: no monthly total unless true; ADR 0014), items[≤ 20]{subscription_id, merchant, plan?, state, price{amount, currency, billing_cycle}, assessment{level, evidence_quality, provisional, usage_missing, policy_version, reasons}, questionnaire?, renewal?{next_renewal, basis}, price_check?{result SAME/YOU_PAY_MORE/YOU_PAY_LESS, official_plan, official_amount, currency, billing_cycle, difference, source_domain, checked_on}, usage?{active_days, window_days, coverage}}}` → `{schema_version, request_id, rules_version, items[{subscription_id, status VALIDATED/REJECTED, action KEEP/REVIEW?, explanation?, facts_used, allowed_actions, rejection_reasons}], agent}`. 503 `LLM_NOT_CONFIGURED` / `LLM_CALL_FAILED` / `LLM_INVALID_OUTPUT`; 422 for a bad request. No user id is sent; subscription ids never reach Groq. Examples: `docs/contracts/ai-api-v1/recommendations-generate/` |
| `POST /v1/chat/respond` | Scoped conversation context + tool permissions → answer with cited tool facts. One step of the loop: returns `TOOL_CALLS` (allowlisted, object arguments, ≤ 4), `ANSWER`, or `REJECTED` (e.g. an amount no tool returned). No user id is ever sent |
| `POST /v1/usage/summarize` | **Built (ADR 0011).** Authorized selected-app daily rows + source/window metadata → existing deterministic Usage Analyzer report; no approved coverage policy or value-policy changes |
| `GET /v1/health` | Health/version only; no user data |

These paths live on the **private** Python host and are never reachable from the mobile app.

Versioned response envelope (proposed; it is not the exact current `AnalysisResult` dataclass — map existing statuses without silently changing analyzer behavior):

```json
{
  "request_id": "req_001", "schema_version": "ai-api-v1",
  "user_ref": "pseudonymous-user-ref",
  "status": "COMPLETED", "result": {"...": "..."},
  "errors": [], "generated_at": "2026-11-25T12:00:00Z"
}
```

**Security:** private networking, least-privilege service-to-service credentials (signed auth/mTLS or equivalent), TLS, strict request validation, bounded input size, rate limits, timeout/retry, trace IDs, redacted structured logs. The AI service must not accept a free-form instruction to fetch arbitrary user data.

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
4. **Subscription Detail** — evidence, next renewal basis, historical prices, permitted observed usage, value level and evidence quality, questionnaire, recommendation and uncertainty.
5. **Review discoveries** — confirm, correct or reject what the Discovery Agent proposed.
6. **Explore** — curated new service matches and supported alternatives; visible pricing region, verification date and source.
7. **Recommendations** — safe suggestions; mark helpful/not helpful, remind, snooze, correct, open verified instructions.
8. **Connections & Privacy** — Gmail/Outlook integration, forwarding instructions, Android access, device coverage, disconnect/revoke, data deletion/export. Outlook consent is separate from Fortis sign-in and clearly explains Microsoft's mailbox-wide permission.
9. **Notifications** — renewals, trial alerts, price increases, stale-source warnings, quiet hours.
10. **Profile & Preferences** — locale, budget/preferences, interests, feedback management.
11. **Chat** — the Chatbot Agent, shown as Fori (centre button of the tab bar); answers must be based on the authenticated user's approved, retrieved records, not ungrounded model speculation. Do not require chat to use the product. The conversation is kept (30 days, "New chat" deletes it); buttons under an answer start another agent only on the user's tap; voice is a Vapi call, after the user's voice consent (ADR 0010).

**Empty state matters:** “No subscriptions discovered from your connected sources” rather than “you have no subscriptions.”

---

## 13. Security, Privacy, Compliance, and Data Retention

Mandatory engineering requirements:

- **Consent per source and purpose**, logged with policy version, granular scopes and timestamp. Revocation stops new collection; losing permission never breaks unrelated product features.
- OAuth state/PKCE where supported, least privilege and encrypted token storage; never put API keys or refresh tokens in the mobile client.
- For Auth0 sessions, a Post Login Action must block unverified database users and add signed `https://fortis.app/connection_strategy` and `https://fortis.app/email_verified` access-token claims. Spring Security requires those claims, accepts only the configured Google and database strategies, and rejects unverified database identities; UserInfo is optional display data only.
- Gmail restricted-scope verification/security requirements and Microsoft Graph scopes must be reviewed before production rollout. Outlook's delegated `Mail.Read` permission is mailbox-wide even though Fortis limits its own manual queries to subscription-related Inbox messages. Do not mark a connector live merely because an API exists.
- Minimal data capture: source excerpts, typed billing fields, selected app identifiers and daily aggregates when practical. Never build the product around unrestricted browsing, SMS, all-notification capture or arbitrary private-file access.
- Strong per-user isolation in controllers/services/repositories; use test fixtures for horizontal privilege escalation.
- Verify inbound email/webhook authenticity; dedupe events; scan document attachments, bound size/time, and treat extracted content as hostile input.
- Defend against prompt injection: emails, invoices and retrieved web pages are data, not instructions. Agent tools are allowlisted and read-only; no model ever gets write authority.
- Web search (SearXNG, which forwards to public search engines, or Exa) receives only agent-written queries about providers, plans and countries, and public URLs — never user emails, receipts or identifiers. SearXNG stays on a private address (it has no authentication); with Exa use only the Zero-Data-Retention endpoints (`/search`, `/contents`).
- Minimize what is sent to the external LLM provider (Groq): redact unnecessary personal fields, send no raw inbox, and record the provider and model for every call.
- Voice calls (ADR 0010) send the user's voice, and Fori's spoken answers, to Vapi and its speech providers. Only after the `VOICE` consent, checked on every call; no recording; Zero Data Retention on in Vapi; the Vapi private key only in the setup script, never in the app or the backend.
- Groq and Exa API keys, OAuth secrets and encryption keys live in a server-side secret manager — never in mobile payloads or Git.
- Research retrieval only from allowlisted domains under each site's terms; community (Reddit) content only through permitted access and never for model training.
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
- No device coverage => unknown usage, `usage_missing = true`, and `INSUFFICIENT_EVIDENCE` when too little else is known.
- Observed Android activity => properly labeled **device-specific** usage; no assertion of total personal usage.
- A trial reminder is not misreported as an actual settled charge.
- A clicked cancellation guidance link is not recorded as confirmed cancellation.
- The value policy returns a policy version, evidence quality and reason codes for every level, including the missing-usage and insufficient-evidence paths.
- Dashboard and Chatbot show the **same** stored value label and reasons.
- Research cites the exact plan/country price with source and date; it never attributes a difference to tax without an official source; expired findings are not shown as current.
- Chatbot calls only allowed tools, is scoped to the logged-in user, and falls back safely when the provider is down.
- Discovery fixture emails produce valid candidates with evidence and `null` for unknown fields.
- Outlook sign-in state is single-use, PKCE- and nonce-bound; a mismatched ID token or missing provider-specific consent cannot create a connection.
- Connecting Outlook queues no scan; a user-triggered scan searches only the Inbox, uses immutable message IDs consistently, deduplicates on reconnect/rescan, and stops before AI handoff when Outlook consent is revoked even if Gmail consent remains active.
- Outlook throttling/reconnect failures are visible and bounded; another user cannot see, scan, or disconnect the connection.
- Recommendation Agent explanations cite actual evidence or say “unknown”; hostile invoice text cannot redirect its behavior.
- Alternative recommendations are withheld/qualified when current region/plan prices are unavailable.
- Synthetic fixtures are never reported as production accuracy.
- Account deletion, credential revocation, safe retries, notification dedupe and failure recovery are tested.

### Metrics

- Extraction: per-field precision/recall, unsupported-field / hallucination rate, reconciliation error rate.
- Data pipeline: ingestion latency, stale connectors, dropped/duplicate event rate, consent compliance.
- Value policy: share of `INSUFFICIENT_EVIDENCE`, label stability across re-runs, user disagreement rate.
- Agents: extraction accuracy, tool-selection accuracy, hallucination/unsupported-claim rate, latency and cost per call.
- Recommendations: judged helpfulness, factual grounding rate, false low-use/cancellation recommendation rate, catalog price freshness.
- Privacy/security: zero cross-user access, timely source revocation, validated source signatures, secure deletion and incident response tests.

**Targets should be set from pilot evaluation.** Do not invent “95% accuracy” or equivalent success claims in project materials.

### Offline evaluation (ADR 0015)

`ai/service/evals/` replays synthetic, hand-labelled cases through the real agent code with recorded model answers. It needs no key, no network and no cost. It reports each metric with its numerator and denominator. It measures the **guardrails**, not a real model's quality, and is never reported as production accuracy. The CI gate is "every mismatch with a label is a documented known gap", not a score threshold. The live tier (`ai/service/evals/live/`, V1: Discovery, Recommendation, Fori) runs a few synthetic cases through the production entry points against Groq. It is opt-in only (`FORTIS_EVAL_LIVE=1`, `--execute`, a key in the environment), capped at 10 cases and 10 calls, never runs in CI, and is never compared with offline scores.

---

## 15. Repository / Monorepo Layout

The repository as it is organized now (adapt these folders; do not create competing ones):

```text
fortis/
  ARCHITECTURE.md                  # this document; keep in repository root
  README.md                        # setup and running instructions
  docs/
    adr/                           # architecture decision records
    archive/                       # superseded neobank architecture (history only)
    # api/openapi.yaml             # public Spring Boot API contract (to add)
    contracts/ai-api-v1/           # Java ↔ Python request/response/error fixtures, synthetic (ADR 0014)
  mobile/                          # Expo React Native / TypeScript
    app/                           # expo-router screens
    src/components/
    src/features/
    modules/                       # Android native module only when needed
  backend/
    core/                          # Spring Boot modular monolith (§5)
      src/main/java/com/fortis/
      src/main/resources/
      src/test/
  ai/
    service/                       # Python service (FastAPI to add)
      fortis_ai/
        analyzers/                 # financial, usage, monitoring  (exists)
        orchestration/             # analysis coordinator          (exists)
        schemas/                   # typed inputs/outputs          (exists)
        value/                     # value assessment policy       (planned)
        agents/                    # discovery, research, recommendation, chatbot (planned)
        tools/                     # retrieval adapters, chatbot tools (planned)
        llm/                       # shared Groq client, model config (planned)
        api/                       # FastAPI routes (planned)
      evals/                       # offline evaluation: synthetic labelled datasets + replay (ADR 0015)
      tests/
  database/
    migrations/                    # PostgreSQL migrations
  shared/
    contracts/                     # shared TypeScript types
    i18n/                          # ar / fr / en
  infra/
    docker/docker-compose.yml      # local Postgres (backend/AI services to add)
  .env.example                     # placeholders only; no secrets
```

**Adapt existing folders rather than creating a second competing app or backend.** Do not commit personal data, secrets, unrestricted email archives, or live credentials.

---

## 16. AI Build Milestones and Ownership

Milestones M1–M4 (Financial Analyzer, Usage Analyzer, Monitoring Engine, Analysis Coordinator) are done (PR #398). Next:

| Milestone | Scope |
|---|---|
| **M5** | Internal questionnaire + `value-v1-draft` policy and tests implemented; rubric approval and user-facing integration pending |
| **M6** | Discovery extraction against fixture emails, while the backend builds Gmail OAuth |
| **M7** | Verified official-price research for a limited set of supported services |
| **M8** | Recommendation Agent + validators; Chatbot with tool use |
| **M9** | Integration, persistence, permissions, end-to-end tests |
| Later (optional) | Permitted Reddit context. (Vapi voice: built, ADR 0010) |

| Workstream | Primary owner | Acceptance test |
|---|---|---|
| Financial / Usage / Monitoring / Coordinator | AI engineer (done) | All local and CI suites pass |
| Canonical subscriptions, user/consent, OAuth, DB tables | Spring Boot/backend | An authenticated user cannot access another user's records; revoke works |
| Discovery and extraction contracts | AI engineer + backend | Fixture emails → valid candidate records with evidence and safe unknowns |
| Questionnaire and assessment | AI engineer + mobile/backend | Same value label/reasons in dashboard and chatbot; missing usage handled |
| Official research adapters + Research Agent | AI engineer + backend | Cited exact plan/country price; no invented tax attribution; cache expiry |
| Recommendation Agent + validation | AI engineer | Options grounded in approved results and sources; no unauthorized actions |
| Chatbot + tool gateway | AI engineer + backend/mobile | Correct tools, user scoping, safe fallback, accurate citations |
| Private API, CI, secrets, integration | AI engineer + backend/DevOps | End-to-end test from app through Java to Python and back |
| Notification outbox | Backend | Database uniqueness + transaction + retry tests |

Model choices must be benchmarked on Fortis-specific fixtures: extraction accuracy, tool selection, hallucinations, latency and cost. **Contract first:** the backend and AI engineer agree on JSON schemas, `subscription_id`/`service_id` mapping, money format and time-zone semantics before building each milestone.

Responsibilities can be paired when staffing differs. Do not imply that each person must run a different microservice.

---

## 17. Extended Twelve-Week MVP Roadmap

| Weeks | Scope | Completion check |
|---|---|---|
| 1–2 | Spring Boot modules, PostgreSQL schema, authentication, consent, shared JSON/OpenAPI contracts | Own-user isolation, migrations and source contracts tested |
| 3 | Synthetic receipts, forwarding intake prototype, provenance and deduplication | Validated evidence and merchant/subscription candidates stored |
| 4 | Discovery Agent against fixture emails | Typed extraction, unknown fields honored, user review of candidates |
| 5 | Connect the Python analyzers (done) to the backend; reminders + outbox | Renewal/trial reminders backed by evidence |
| 6–7 | Mobile dashboard/connections, questionnaire + Value Assessment Policy | App displays evidence, “unknown” and the value level |
| 8 | Research Agent (limited services), Recommendation Agent + validators, Chatbot | Grounded, cited keep/review/alternative suggestions |
| 9 | Android selected-app usage **opt-in pilot** if feasible | Daily summaries; device/window coverage and revocation work |
| 10 | Alternative comparison trial; optional Windows desktop feasibility only | Verified price compare; desktop not MVP dependency |
| 11 | Security, privacy, insufficient-evidence paths, LLM failure handling | Cross-user tests, deletion, revoked credentials, no false cancellation |
| 12 | Pilot demo + evaluation report | `receipt -> evidence -> subscription -> value assessment -> recommendation -> mobile` |

### MVP versus later stages

**Must have for initial demo:** synthetic or forwarded receipt, Spring Boot/Postgres, Discovery Agent, deterministic renewal/cost calculation, safe recommendation, basic Expo UI, source evidence and privacy controls.

**MVP if feasible:** limited approved Gmail connection, initial curated catalog, user preference matching, Research Agent for a few supported services, Chatbot.

**Later / conditional:** Android usage collection after permission/policy review, provider API adapters, Android notifications, Windows/macOS desktop companion, iOS device-activity research. **Never reintroduce browser extension as a default.**

---

## 18. First Vertical Slice: Build This Before Anything Else

**Goal:** Demonstrate an evidence-backed subscription result visible in the app without needing live inbox credentials.

1. Bootstrap local Docker Compose with PostgreSQL, Spring Boot backend, and private Python AI service.
2. Add schema migrations and a single test user / server-validated auth fixture.
3. Implement `POST /v1/evidence/receipts` with a synthetic text receipt and idempotency key.
4. Save an evidence row and invoke `POST /v1/discovery/extract` using sanitized text; store the result as a discovery candidate.
5. Confirm the candidate (fixture user), validate typed fields against evidence, normalize known merchant and reconcile the subscription in a single transaction.
6. Call `POST /v1/analysis/run` (the existing Financial Analyzer + Monitoring Engine): monthly equivalent with original amount retained; renewal reminder only if a supported date is present.
7. Store the reminder and its outbox event in one transaction.
8. Call `POST /v1/value/assess` (may return `INSUFFICIENT_EVIDENCE`) and produce a deterministic template recommendation.
9. Implement `GET /v1/subscriptions`, detail/evidence, and `GET /v1/recommendations`.
10. Display one correctly labeled subscription card in Expo: merchant, amount, cycle, renewal, evidence, source/coverage, safe action.
11. Add integration tests for unknown date, duplicate event, hostile receipt, and another user's access.
12. Only then integrate real forwarding/Gmail, preferences/catalog, the Research Agent, LLM recommendations and the Chatbot.

**Definition of done (first vertical slice):** Running a documented test fixture creates exactly one user-owned subscription with cited source evidence, a correctly calculated monthly-equivalent cost, optional supported alert, and a conservative user-visible recommendation; it survives service restarts and passes isolation/deduplication tests.

---

## 19. Non-Negotiable Design Invariants

1. User/source consent is verified before ingestion or device monitoring.
2. No browser extension or website-activity collection.
3. All external client data passes through Spring Boot ownership and validation. The Python service never connects to the production database.
4. PostgreSQL is the canonical system of record; LLM responses are derived, never authoritative by themselves.
5. Agent output is schema-constrained, source-grounded, bounded, and auditable.
6. Missing data ≠ observed zero. Partial coverage ≠ full usage.
7. App installation ≠ paid subscription. Invoice ≠ settled charge. Cancellation guidance ≠ confirmed cancellation.
8. Money uses decimal types, original currency/billing interval, and explicit comparison assumptions.
9. Value labels come only from the versioned Value Assessment Policy; it can return `INSUFFICIENT_EVIDENCE`, and no LLM can change a stored label.
10. Deterministic validation is separate from the LLM's proposal; no agent has payment or cancellation authority; no autonomous cancellations.
11. Every price, tax or alternative claim carries source, country, plan, retrieval date and verification state; model memory is never evidence.
12. Sources are revocable; device and user data remain isolated; deletion/retention are designed into the system.
13. External APIs and iOS/Android permissions are **capability and approval dependent**, not guaranteed.
14. V1 is a modular monolith; defer microservices and infrastructure complexity until justified.
15. The first deployable product must be valuable with email/receipts alone; optional usage tracking should enhance, never gate, discovery.

---

## 20. Unresolved Decisions and Sensible Temporary Defaults

These are **not approved product facts**. Capture them in ADRs or issue tickets and revisit with real evidence:

| Open decision | Temporary implementation default |
|---|---|
| Authentication provider/session method | **Accepted default (ADR 0014):** Auth0 Universal Login for Google and email/password accounts, native Authorization Code + PKCE, Auth0-hosted email verification, and Spring Security JWT validation. Fortis stores no passwords or verification codes. An Auth0 Login Flow Action must block unverified database users and issue signed connection-strategy/email-verification claims that Spring Security requires; live provider setup and end-to-end testing are required before production |
| Gmail scopes, OAuth owner, consent UI, initial sync mode | Gmail first; build with synthetic/forwarded receipts and fixture emails; keep OAuth behind a feature flag until Google review succeeds. Built (ADR 0006, proposed): `gmail.readonly`, backend-owned OAuth, on-demand scans of the last 180 days (≤ 30 messages); scheduled re-scans not built |
| Outlook mailbox access and Microsoft sign-in | Separate mailbox authorization from Fortis identity. Accepted implementation default (ADR 0007): backend-owned Microsoft OAuth with delegated `Mail.Read`; disclose that Microsoft grants mailbox-wide access, but Fortis searches subscription-related Inbox messages only after an explicit user request (last 180 days, ≤ 30 unique messages). No initial or scheduled scan. A tenant may require admin consent; report it without bypass. Microsoft sign-in for Fortis is not added |
| Secret storage for OAuth tokens | **Not chosen yet.** V1 default (ADR 0006): AES-256-GCM in `connection_secrets`, key `FORTIS_TOKEN_ENCRYPTION_KEY` outside the database; swap for a managed secret store behind the `TokenVault` interface |
| Whether the four agent roles are separate workflows | One Python service, one shared Groq client, per-role instructions and tool permissions |
| Value policy rubric, questionnaire fields, insufficient-evidence fallback | Conservative, documented `value-v1`; prefer `INSUFFICIENT_EVIDENCE` over a guess; team approval before display |
| Groq model availability, quotas and API budget | Model IDs in environment config; verify live docs and account quotas before deployment; deterministic fallbacks when unavailable |
| Supported providers/countries and research freshness | Small allowlist of official sources; every finding has `retrieved_at` and `expires_at`; stale findings are not shown as current. Price check (ADR 0007): country `MA` for everyone until users have a billing country; verified prices fresh 7 days, "no verified price" (none found, or none confirmed) 1 day; 10 new checks per user per hour. Lookup time budget 120 s (`RESEARCH_LOOKUP_DEADLINE_SECONDS`, 10–140 s; ADR 0014) |
| Official-domain allowlist per provider (SearXNG `site:` / Exa `includeDomains`) | **Draft in code (ADR 0007): `official-domains-v1-draft`, 21 providers in `price_lookup.OFFICIAL_DOMAINS`; the team must approve it.** Before that draft: the team must approve the list per provider. Until then the system prompt asks for official pages, every claim cites its URL, and validators (M7) must check the source domain before a finding is stored. Live tests (2026-11-26) for a Netflix Morocco query: Exa returned only third-party pages; SearXNG returned netflix.com pages mixed with third-party ones |
| Official tax-authority domains per country | **Draft in code (ADR 0017): `official-tax-domains-v1-draft`, 14 countries in `tax_lookup.OFFICIAL_TAX_DOMAINS`, plus ec.europa.eu for EU members; the team must approve it.** US not listed (no national VAT). Morocco's rate is verified from the tax code PDF on tax.gov.ma (2022 edition as linked on 2026-12-07) |
| News sites allowed for provider news | **Draft in code (ADR 0018): `news-sources-v1-draft`, 33 sites in `news_lookup.NEWS_DOMAINS` (international, tech, French, Moroccan), plus each provider's official domains; the team must approve it.** Articles older than 90 days are not shown |
| Permitted Reddit/community access | Off by default; only via compliant, permitted API access; never for model training |
| Canonical `subscription_id` / `service_id` mapping, money format, time zones, API versions | Decimal strings in JSON, ISO currency, IANA time zones, `schema_version` on every contract |
| Migration owner / reconciling existing schema | Backend owns migrations; reconcile `database/migrations` (PR #400) with §6 before adding tables |
| Chat and model-output retention | Minimal content references, short retention, user deletion. Built: 30 days after the last message; "New chat" deletes a conversation now (ADR 0009). Voice (ADR 0010): audio goes to Vapi, Deepgram and ElevenLabs only during a call, after the `VOICE` consent; Fortis stores no audio; Vapi recording is off, and Zero Data Retention must be turned on in Vapi's dashboard. CNDP review and a data-processing agreement with Vapi are needed before real users |
| New-service catalog supply and price updates | Small manually verified catalog with `verified_at` and regional availability |
| Interest relevance formula | Explicit preference-to-category matching with user correction; version the mapping |
| Android app availability and permission feasibility | Separate controlled pilot; no Android requirement to use Fortis |
| Exact queue/broker | Transactional outbox + scheduled/worker processing first; introduce broker if needed |
| Renewal reminder lead time and push behavior | Renewal lead-time options 1/3/7 days, default 7; push is opt-in per device and uses a generic payload. Existing trial reminder defaults remain unchanged |
| Document retention and training-data use | Minimize/short retention, no training on personal receipts without approved purpose, policy and consent |
| Pricing conversion between currencies | Keep native currencies; only convert with recorded rate, timestamp and source |
| Hosting of the backend and the AI service | **Chosen by the owner (ADR 0019, proposed):** Railway, two services built from `backend/core/Dockerfile` and `ai/service/Dockerfile`; the AI service is private (no public domain, service token); PostgreSQL on Neon; Exa as web search; Groq free plan for now. Runbook: `docs/railway-deploy.md` |
| Public deployment region, external LLM data transfer, compliance | Confirm Moroccan CNDP and international-transfer duties (including sending data to Groq) with qualified legal advice |
| Who reviews/merges PRs; integration acceptance criteria | To agree at the next team meeting |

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
9. **Respect feature gates**: the LLM provider, Gmail integration, research sources, Android monitoring, provider APIs, and desktop companion may be unavailable without breaking the basic app.
10. **Keep this document updated** when decisions are approved; add ADRs for changes, especially if proposing a browser extension, bank integration, full tracking, or additional LLM agents.

### Recommended first request to Claude

> Read `ARCHITECTURE.md` fully. Inspect the existing repository. Report the gap between current code and the architecture. Then implement only the first vertical slice in §18: synthetic receipt ingestion, schema validation, Spring Boot ↔ FastAPI Discovery Agent integration, PostgreSQL evidence/subscription storage, deterministic renewal/cost rules, and an Expo subscription display. Add migrations, contract tests, and instructions to run locally. Do not implement a browser extension, banking features, or any custom model trained on fake data. Explain every unresolved integration as a limitation instead of claiming it works.

---

## 22. Source Material and Scope of This Handoff

This document reconciles the supplied planning materials; it does not replace testing, regulatory approval, or implementation evidence:

- **`Fortis_AI_Architecture_and_Database_Design.pdf`** (2026-11-25) — four agent roles on Groq, deterministic Value Assessment Policy replacing the MLP, Research and Chatbot agents, Java–Python contract, database requirements, milestones M5–M9.
- **`Fortis_Integrated_Technical_Blueprint_v3.pdf`** — integrated no-extension architecture, component roles, data source priority and staged roadmap (its MLP parts are superseded).
- **`Fortis_Neural_Network_Classification_Overview.docx`** — privacy safeguards, new and alternative recommendations; its 7→16→8→3 network design is **superseded**.
- **`Fortis_Model_vs_APIs_One_Month_Plan.docx`** — model/API division of labor, week-1 contract agreement and four-week prototype plan.
- **`Fortis_Technical_Blueprint_No_Browser_Extension_v2.pdf`** — detailed backend modules, consent/evidence lifecycle, security and original MVP infrastructure.
- **`Fortis_Complete_Technical_Blueprint(1).pdf`** — historical baseline; its Chrome extension/website-activity sections are **superseded and must not be implemented**.

**Final architectural summary:**

> **Fortis = Expo mobile app + Spring Boot modular monolith + PostgreSQL + private Python FastAPI service (3 deterministic analyzers + coordinator + Value Assessment Policy + 4 Groq LLM agents: Discovery, Research, Recommendation, Chatbot) + Spring Boot orchestrator + outbox.**
>
> Subscription discovery is evidence-based. Usage monitoring is optional, scoped and incomplete by design. Recommendations are explainable suggestions, not autonomous cancellation decisions. **No browser extension. No bank integration.**
