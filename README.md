# Fortis

**AI-native neobank powered by Bank of Africa.** BOA owns the bank; Fortis owns the experience.

👉 Read **[ARCHITECTURE.md](ARCHITECTURE.md)** first. It is the source of truth.

## Repository layout

```
apps/
  api/                 Fortis API — the edge entry point (§5)
  mobile/              React Native + Expo, 4 tabs (§4.1)
  web/                 Customer web banking, Next.js (§4.2)
  admin/               Admin Portal + Admin AI Agent UI, Next.js (§4.3)
  developer-portal/    Partner docs, Next.js (§4.4)
services/              Core platform services (§6)
  identity  kyc  customer  account  payments  card
  transaction  notification  risk-fraud  support  audit
ai/                    AI platform layer (§8)
  assistant  orchestrator  tool-gateway  policy-engine  admin-agent
  financial-intelligence  transaction-classification  rag  ops-copilot
packages/
  banking-provider/    BankingProvider + Mock / Sandbox / Production BOA (§9)
  contracts/           Shared domain types
  events/              Kafka topics + EventBus (§7)
  db/                  Postgres schemas + migrations (§10)
  i18n/                Arabic (RTL), French, English
  observability/       Logger (redacts secrets), OpenTelemetry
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
