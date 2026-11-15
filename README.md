# Fortis

**Subscription intelligence — not a bank.** Fortis finds your subscriptions from the receipts and sources you choose, tracks renewals and costs, and explains what to keep, review, or replace.

👉 Read **[ARCHITECTURE.md](ARCHITECTURE.md)** first. It is the source of truth.

> The folders below were scaffolded for the earlier neobank plan (archived in `docs/archive/`); their `§` numbers refer to that version. See [ADR 0002](docs/adr/0002-subscription-intelligence-pivot.md) for what changes.

## Repository layout

```
ai/                    AI platform layer (§8)
  assistant  orchestrator  tool-gateway  policy-engine  admin-agent
  financial-intelligence  transaction-classification  rag  ops-copilot

backend/               Everything server-side
  api/                 Fortis API — the edge entry point (§5)
  services/            Core platform services (§6)
    identity  kyc  customer  account  payments  card
    transaction  notification  risk-fraud  support  audit
  banking-provider/    BankingProvider + Mock / Sandbox / Production BOA (§9)
  events/              Kafka topics + EventBus (§7)
  observability/       Logger (redacts secrets), OpenTelemetry

frontend/              Web clients (Next.js)
  web/                 Public site + customer web banking (§4)
  admin/               Admin Portal + Admin AI Agent UI (§4.1)
  developer-portal/    Partner docs (§4)

mobile/                React Native + Expo app: Home · Subs · Insights · Profile (§2.2)

database/              Postgres schemas + migrations (§10)

shared/                Used by every section
  contracts/           Shared domain types
  i18n/                Arabic (RTL), French, English

infra/                 Docker, Kubernetes, Terraform, monitoring (§10–11)
tests/e2e/             End-to-end flows
docs/                  Diagram + ADRs
```

## Getting started

```bash
pnpm install
cp .env.example .env
pnpm infra:up          # Postgres, Redis, Kafka, MinIO, Prometheus, Grafana (needs Docker)
pnpm --filter @fortis/api dev      # http://localhost:4000/health
pnpm --filter @fortis/admin dev    # http://localhost:3001
pnpm --filter @fortis/mobile dev   # Expo
pnpm test
```

Development uses the **Mock BOA provider** (`BANKING_PROVIDER=mock`), so no bank access is needed.
