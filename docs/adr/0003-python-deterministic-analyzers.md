# ADR 0003 — Implement the deterministic analyzers in Python (proposal)

**Status:** **PROPOSED — requires team review.** Not accepted. Until it is accepted, `ARCHITECTURE.md` remains the source of truth and has deliberately not been changed. Scope of the experiment: the `feature/fortis-ai` branch.

**Date:** 2026-11-20

## Context

- `ARCHITECTURE.md` (edition 2026-11-14) places the three deterministic analyzers — Financial Analyzer, Usage Analyzer, Monitoring Engine — inside the **Spring Boot** modular monolith (§2 diagram "Rules" box, §3 table, §5 packages `finance/`, `usage/`, `monitoring/`). The private Python FastAPI service holds only the two LLM agents and the MLP (§3, §11.2).
- Spring Boot does **not exist** in the repository yet. The only running backend is the legacy TypeScript/Fastify API in `backend/api` (see [ADR 0002](0002-subscription-intelligence-pivot.md)).
- The MLP's seven semantic features (§9.2) are largely analyzer outputs: `monthly_equivalent_price` (Financial), `monthly_usage_hours` / `weekly_usage` / `usage_frequency` (Usage), `price_change_indicator` (Financial), `subscription_duration`. §15 already places `app/ml/features.py` in the Python service. Computing features in one language and analyzer results in another risks two diverging definitions of the same number.
- The ML/AI workstream needs working, tested analyzers now to build feature snapshots and a rules baseline (§9.4), without waiting for the Java backend.

## Proposed decision

1. **Analyzers are pure Python functions** in `ai/service/fortis_ai/analyzers/` — deterministic, no I/O, no database, no network, no LLM. Same input → same output. Each result carries the assumption used so it can be explained and audited.
2. **The analyzers are not a system of record.** They compute; they never persist, never decide subscription state, never send notifications. Persistence, ownership checks, consent and user identity stay in the backend (§19 rules 3–4).
3. **Interim backend:** on this branch the existing TypeScript/Fastify backend is treated as the current system of record. This does not replace the Spring Boot target in `ARCHITECTURE.md`; it only avoids blocking on it. Nothing in `backend/` is modified by this ADR.
4. **Integration path (staged):**
   - **Stage 1 (this milestone):** importable library + unit tests only. No HTTP, no FastAPI.
   - **Stage 2:** expose the analyzers through the private FastAPI service as internal endpoints (proposed name: `POST /internal/analyze/financial`; this endpoint is **not** in §11.2 and would need to be added). The backend calls it service-to-service, validates the response, and stores it with the analyzer version. The mobile app never calls Python directly (§2 trust boundary).
   - **Stage 3:** when Spring Boot exists, the team chooses between keeping the Python endpoint or porting the functions to Java with the Python tests as the reference fixtures.
5. **Money contract at the boundary:** JSON amounts are **decimal strings** (§11.3), parsed to Python `Decimal`. `shared/contracts` currently uses integer minor units (`Money.amount: number`); conversion happens at the backend boundary until the contracts are reconciled into one versioned schema (§21 rule 5).

## Temporary defaults used by Milestone 1 (replaceable, per §20)

| Topic | Default |
|---|---|
| Billing cycles | `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, `UNKNOWN` |
| Weekly → annual | × 52 weeks (not 52.18); monthly = annual ÷ 12 |
| Quarterly | monthly = amount ÷ 3; annual = amount × 4 |
| Yearly | monthly = amount ÷ 12 |
| Unknown cycle or amount | No equivalent computed (`None`), never `0` |
| Precision | Explicit 34-digit `Decimal` contexts (never the caller's thread context). Multiplications and sums are exact (an `Inexact` trap raises otherwise); only divisions by 3 or 12 round, at 34 digits. No rounding before display |
| Display rounding | `ROUND_HALF_UP` to 2 decimal places, display only, in an explicit display context |
| Totals | Monthly total = sum of exact annual equivalents ÷ 12 (one division), so half-cent totals aren't displayed one cent low |
| Currency | **Format only**: 3 uppercase letters. Not checked against the ISO 4217 list (`ABC`, `XXX` pass); no dependency added. Never converted, never summed across currencies |
| Amount input | `Decimal`, `int`, or plain decimal string (`"110.00"`); floats, booleans, NaN/Infinity, exponents in strings, thousands separators, zero and negative amounts are rejected |
| Amount limits | `0.0001` ≤ amount ≤ `999,999,999,999.9999`; at most 4 decimal places (the largest ISO 4217 minor unit; trailing zeros ignored); strings at most 32 characters. These bounds are what make 34 digits provably enough for exact display rounding (reasoning in `fortis_ai/schemas/money.py`) |
| Zero / free / discount | Zero prices are rejected. Free plans, trials and discounts need a separate application-layer representation (subscription state, discount record with evidence) |
| Display decimals | Always 2, even for currencies with 0 or 3 minor-unit digits |

## Consequences

- **Positive:** one definition of each feature/analyzer number shared by the rules baseline and the MLP pipeline; fast unit testing; no dependency on the unbuilt Java backend.
- **Negative:** contradicts §3/§5 of `ARCHITECTURE.md` until accepted; adds a service-to-service hop for numbers the backend could compute itself; risk of duplicated logic if Java later re-implements it (mitigated by sharing test fixtures).
- **If accepted**, `ARCHITECTURE.md` must be updated in: §2 (move "Rules" into the Python subgraph or mark as callable), §3 (component location), §5 (`finance/`, `usage/`, `monitoring/` become callers/persisters), §11.2 (new internal endpoint), §15 (`ai/service/`, `ai/training/` paths instead of `services/ai/`, `ml/`).
- **If rejected**, the Python code remains useful as the ML feature pipeline and as reference fixtures for the Java port.

## Alternatives considered

- **Java-first (as written in `ARCHITECTURE.md`):** blocked until Spring Boot is scaffolded.
- **Python as reference only, Java owns production (Option B):** same logic in two languages from day one.
- **TypeScript in `backend/`:** `backend/` is legacy relative to the target, and the ML pipeline is Python.

## Open questions for review

1. Who owns the analyzer contract (backend or ML team)?
2. Is `× 52` acceptable for weekly plans, or should it be `365.25 / 7`?
3. How are free plans, trials and discounts represented at the application layer (zero prices are rejected by the analyzer)?
4. Should the currency be restricted to an explicit, versioned allowlist (today `shared/contracts` has `MAD`, `EUR`, `USD`), or validated against the full ISO 4217 list (which needs a data source or dependency)?
5. Should display use each currency's ISO minor-unit digits instead of always 2?
6. Are the amount limits (≤ 999,999,999,999.9999, ≤ 4 decimal places) acceptable for all target markets?
