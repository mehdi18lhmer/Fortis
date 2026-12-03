# Fortis

**Subscription intelligence — not a bank.** Fortis finds your subscriptions from the receipts and sources you choose, tracks renewals and costs, and explains what to keep, review, or replace.

👉 Read **[ARCHITECTURE.md](ARCHITECTURE.md)** first. It is the source of truth.

## Repository layout

```
mobile/                Expo (React Native) app — the product
backend/core/          Spring Boot modular monolith — the only system of record (§5)
ai/service/            Python analyzers: financial, usage, monitoring, coordinator (ADR 0003)
database/              PostgreSQL migrations (§6)
shared/
  contracts/           Shared TypeScript types
  i18n/                Arabic (RTL), French, English
infra/                 Local PostgreSQL + SearXNG web search (Docker)
docs/                  ADRs + archived neobank architecture (history only)
```

## Getting started

```bash
pnpm install
pnpm --filter @fortis/mobile dev   # Expo app
pnpm test                          # TypeScript tests
pnpm infra:up                      # local PostgreSQL + SearXNG (needs Docker and .env)

cd ai/service && python3 -m venv .venv && source .venv/bin/activate
pip install -e ".[test]" && python -m pytest   # Python analyzer tests
```

The app has **no demo data**: it starts empty. Sign-up, log-in, Gmail and the forwarding address need the Fortis backend and say "Not available yet" until it exists.
