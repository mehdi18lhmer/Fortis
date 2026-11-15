# ADR 0002 — Fortis is subscription intelligence, not a neobank

**Status:** accepted (2026-11-14, new `ARCHITECTURE.md` edition)

## Context
The first architecture described an AI-native neobank powered by Bank of Africa (accounts, cards, transfers, a BOA banking-provider layer, Kafka, many TypeScript services). The product owner has replaced it with an integrated blueprint (V3 + the two AI/ML team documents): a bank-independent subscription-intelligence app.

## Decision
- `ARCHITECTURE.md` at the repo root is the new edition. The old one is archived in `docs/archive/` with its diagram.
- Target stack: Expo app → Java Spring Boot modular monolith → PostgreSQL, plus a private Python FastAPI AI/ML service (Discovery Agent, Recommendation Agent, supervised MLP with abstention).
- No bank integration, no browser extension, no automatic cancellations (§0, §19).
- Keep the current folder layout (`ai/`, `backend/`, `frontend/`, `mobile/`, `database/`, `shared/`) and adapt it, per §15/§21.

## Consequences
- `mobile/` already matches the product (subscription tracker UI with demo data).
- `backend/` (TypeScript services, `banking-provider`, Kafka bus) and `ai/` (neobank AI packages) are legacy relative to the target. Replacing them is a separate, agreed piece of work; nothing is deleted without the owner's approval.
- ADR 0001 (modular monolith first) still holds in spirit; the monolith becomes Spring Boot instead of TypeScript packages.
- Next build step is the §18 first vertical slice.
