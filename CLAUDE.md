# Fortis

**Before any work in this repo, read [`ARCHITECTURE.md`](ARCHITECTURE.md) in full.** It is the single source of truth (edition 2026-11-14).

Fortis is an **independent subscription-intelligence app — not a bank**. It discovers subscriptions from sources the user authorizes (receipts, forwarding, uploads, Gmail/Outlook when approved), tracks renewals and costs, optionally measures permitted app usage, and gives explainable keep / review / replace suggestions. **No bank integration. No browser extension. No automatic cancellations.**

Target system: Expo mobile app → Spring Boot modular monolith (only system of record) → PostgreSQL, plus a private Python FastAPI AI/ML service (2 LLM agents: Discovery + Recommendation, and a supervised MLP that can abstain).

## Rules for every change

- Check it against **§0** (instructions) and **§19** (non-negotiable invariants). Use §20 defaults for anything unsettled, and say so.
- If a change needs the architecture to change, update `ARCHITECTURE.md` first and add an ADR in `docs/adr/`.
- Never claim an integration, model, or feature works without an end-to-end test. Label demo/mock data as demo.

## Where the code stands (2026-11-14)

The repo was scaffolded for the **old neobank architecture** (archived at `docs/archive/ARCHITECTURE-neobank-2026-10.md`). Comments citing "ARCHITECTURE.md §N" in `ai/` and `backend/` refer to that archived version. See [ADR 0002](docs/adr/0002-subscription-intelligence-pivot.md).

| Folder | Status against the new architecture |
|---|---|
| `mobile/` | Expo app built from the UI/UX design (11 screens), in-memory demo data. Closest to the target. |
| `backend/` | TypeScript services + `banking-provider` (BOA) + Kafka event bus — **legacy**; target is Java Spring Boot (§5). |
| `ai/` | TypeScript neobank AI packages — **legacy**; target is Python FastAPI with Discovery/Recommendation agents + MLP (§3, §9). |
| `database/` | Postgres migrations for the old model — to be replaced by the §6 schema. |
| `frontend/` | Marketing website; a web dashboard is optional later (§2). |
| `shared/` | `contracts` (TS types incl. subscription types) and `i18n` (en/fr/ar). |

Keep this layout (the user organized it on purpose); §15 of the architecture says to adapt existing folders, not create competing ones. Do not delete legacy code without asking.

First build target: the **§18 vertical slice** (synthetic receipt → validated subscription → PostgreSQL → renewal/cost rules → conservative recommendation → Expo card).

Note: `~/Downloads/CLAUDE.md` (MaghrebVoyage brief) is a different project and does **not** apply to this repo.
