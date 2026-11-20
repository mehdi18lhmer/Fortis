# Fortis AI service (Python)

Private Python intelligence code for Fortis. **Status: proposal on `feature/fortis-ai`, see [ADR 0003](../../docs/adr/0003-python-deterministic-analyzers.md) (pending team review).**

This folder sits next to the legacy TypeScript packages in `ai/` (neobank era) and does not replace or depend on them.

## What is here (Milestone 1)

| Path | Purpose |
|---|---|
| `fortis_ai/schemas/money.py` | `BillingCycle` enum and validation for amounts (`Decimal`), currencies, and display rounding |
| `fortis_ai/analyzers/financial.py` | Financial Analyzer: `monthly_equivalent()` and `totals_by_currency()` |
| `tests/test_financial.py` | Unit tests (synthetic fixtures) |

Everything is pure Python with no dependencies at runtime. No FastAPI, TensorFlow, or LLM clients yet.

## Rules the code enforces

- Money is `Decimal`. Floats, booleans, NaN/Infinity, exponents in strings, thousands separators, zero and negative amounts are rejected.
- **Input limits:** amounts from `0.0001` to `999,999,999,999.9999`, at most 4 decimal places (trailing zeros ignored), strings at most 32 characters. Out-of-range input raises `InvalidMoneyError` instead of being silently rounded.
- Supported cycles: `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, `UNKNOWN`. `UNKNOWN` means no equivalent is computed (`None`, never `0`).
- Intermediate values keep full precision (34 significant digits). Multiplications and sums are exact (any rounding raises). Only display values are rounded, `ROUND_HALF_UP` to 2 decimals.
- All arithmetic uses explicit `decimal` contexts, so results don't depend on the caller's `decimal.getcontext()`.
- Currencies are never converted or added together. Items with unknown amount or cycle are counted in `excluded_unknown`, not as zero.
- Monthly totals are computed as `sum(annual equivalents) / 12`, so a half-cent total such as 0.435 displays correctly as 0.44.
- Every result carries the `assumption` used and `analyzer_version`.

The reasoning for why 34 digits is enough under these limits is in the docstring of `fortis_ai/schemas/money.py`. Weekly uses 52 weeks per year: a temporary default listed in ADR 0003.

## Known limitations (by design for this milestone)

- **Currency codes are checked for format only** (three uppercase letters), not ISO 4217 membership: `ABC` and `XXX` pass. No dependency was added; an explicit allowlist in the shared contract is the proposed fix (ADR 0003, open question 4).
- **Zero prices are rejected.** Free plans, free trials and discounts need their own representation at the application layer (subscription state, a discount record with evidence), not a 0.00 price.
- **Display is always 2 decimals**, including for currencies with 0 (JPY) or 3 (KWD, TND) minor-unit digits.

## Usage

```python
from fortis_ai.analyzers.financial import monthly_equivalent, totals_by_currency

canva = monthly_equivalent("110.00", "MAD", "MONTHLY")
canva.monthly_equivalent_display   # Decimal('110.00')
canva.annual_equivalent_display    # Decimal('1320.00')

adobe = monthly_equivalent("260.00", "MAD", "UNKNOWN")
adobe.monthly_equivalent           # None — cycle unknown, nothing guessed

totals = totals_by_currency([canva, adobe])
totals.by_currency["MAD"].monthly_total_display  # Decimal('110.00')
totals.excluded_unknown                           # 1
```

## Running the tests

Requires Python 3.11+. From `ai/service/`:

```bash
python3 -m venv .venv
.venv/bin/pip install -e '.[test]'
.venv/bin/python -m pytest
```

The repository `.gitignore` ignores the virtual environment and Python caches (`.venv/`, `__pycache__/`, `.pytest_cache/`, `*.egg-info/`).

## Integration (planned, not implemented)

Stage 2 of ADR 0003: expose the analyzers through a private FastAPI endpoint that only the backend calls. The current backend is the TypeScript/Fastify API in `backend/api`. JSON amounts will be decimal strings; `shared/contracts` still uses integer minor units, so the boundary needs a conversion until the contracts are reconciled.
