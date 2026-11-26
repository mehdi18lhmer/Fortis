# Fortis

**Before any work in this repo, read [`ARCHITECTURE.md`](ARCHITECTURE.md) in full.** It is the single source of truth (edition 2026-11-26).

Fortis is an **independent subscription-intelligence app — not a bank**. It discovers subscriptions from sources the user authorizes (receipts, forwarding, uploads, Gmail/Outlook when approved), tracks renewals and costs, optionally measures permitted app usage, and gives explainable keep / review / replace suggestions. **No bank integration. No browser extension. No automatic cancellations.**

Target system: Expo mobile app → Spring Boot modular monolith (only system of record) → PostgreSQL, plus a private Python FastAPI service: deterministic analyzers + Value Assessment Policy, and 4 Groq LLM agents (Discovery, Research, Recommendation, Chatbot). No neural network ([ADR 0004](docs/adr/0004-four-agents-groq-value-policy.md)).

## Rules for every change

- Check it against **§0** (instructions) and **§19** (non-negotiable invariants). Use §20 defaults for anything unsettled, and say so.
- If a change needs the architecture to change, update `ARCHITECTURE.md` first and add an ADR in `docs/adr/`.
- Never claim an integration, model, or feature works without an end-to-end test. Label demo/mock data as demo.

## Where the code stands (2026-11-26)

The old **neobank** code (TypeScript backend services, BOA bank mock, Kafka, neobank AI packages, web frontends, k8s/terraform) was deleted on 2026-11-26 — it lives only in git history and `docs/archive/`. See [ADR 0002](docs/adr/0002-subscription-intelligence-pivot.md).

| Folder | Status against the new architecture |
|---|---|
| `mobile/` | Expo app built from the UI/UX design. **No demo data**: starts empty; sign-up, log-in, Gmail and forwarding show "Not available yet" until the backend exists. |
| `backend/core/` | Java Spring Boot modular monolith (§5) — the user writes this. |
| `ai/service/` | Python deterministic analyzers (financial, usage, monitoring, coordinator) — ADR 0003. |
| `database/` | Postgres migrations (the §6 schema arrives with PR #400). |
| `infra/` | Docker: local PostgreSQL + self-hosted SearXNG web search (ADR 0005). |
| `shared/` | `contracts` (subscription types) and `i18n` (en/fr/ar). |

Keep this layout (the user organized it on purpose); §15 of the architecture says to adapt existing folders, not create competing ones. Do not delete code without asking.

First build target: the **§18 vertical slice** (synthetic receipt → validated subscription → PostgreSQL → renewal/cost rules → conservative recommendation → Expo card).

Note: `~/Downloads/CLAUDE.md` (MaghrebVoyage brief) is a different project and does **not** apply to this repo.
