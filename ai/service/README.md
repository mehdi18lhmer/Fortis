# Fortis AI service (Python)

Private Python intelligence code for Fortis. **Status: proposal on `feature/fortis-ai`, see [ADR 0003](../../docs/adr/0003-python-deterministic-analyzers.md) (pending team review).**

This folder sits next to the legacy TypeScript packages in `ai/` (neobank era) and does not replace or depend on them.

## What is here

| Path | Milestone | Purpose |
|---|---|---|
| `fortis_ai/schemas/money.py` | 1 | `BillingCycle` enum and validation for amounts (`Decimal`), currencies, and display rounding |
| `fortis_ai/analyzers/financial.py` | 1 | Financial Analyzer: `monthly_equivalent()` and `totals_by_currency()` |
| `fortis_ai/schemas/usage.py` | 2 | Usage inputs: `DailyUsageSummary`, `SourceCoverage`, `ObservationWindow`, `CoveragePolicy`, coverage states |
| `fortis_ai/analyzers/usage.py` | 2 | Usage Analyzer: `analyze_usage()` and its result types |
| `tests/test_financial.py`, `tests/test_usage.py` | 1, 2 | Unit tests (synthetic fixtures) |

Everything is pure Python with no dependencies at runtime. No FastAPI, TensorFlow, LLM clients, or monitoring collectors yet.

## Financial Analyzer: rules the code enforces

- Money is `Decimal`. Floats, booleans, NaN/Infinity, exponents in strings, thousands separators, zero and negative amounts are rejected.
- **Input limits:** amounts from `0.0001` to `999,999,999,999.9999`, at most 4 decimal places (trailing zeros ignored), strings at most 32 characters. Out-of-range input raises `InvalidMoneyError` instead of being silently rounded.
- Supported cycles: `WEEKLY`, `MONTHLY`, `QUARTERLY`, `YEARLY`, `UNKNOWN`. `UNKNOWN` means no equivalent is computed (`None`, never `0`).
- Intermediate values keep full precision (34 significant digits). Multiplications and sums are exact (any rounding raises). Only display values are rounded, `ROUND_HALF_UP` to 2 decimals.
- All arithmetic uses explicit `decimal` contexts, so results don't depend on the caller's `decimal.getcontext()`.
- Currencies are never converted or added together. Items with unknown amount or cycle are counted in `excluded_unknown`, not as zero.
- Monthly totals are computed as `sum(annual equivalents) / 12`, so a half-cent total such as 0.435 displays correctly as 0.44.
- Every result carries the `assumption` used and `analyzer_version`.

The reasoning for why 34 digits is enough under these limits is in the docstring of `fortis_ai/schemas/money.py`. Weekly uses 52 weeks per year: a temporary default listed in ADR 0003.

## Financial Analyzer: known limitations (by design for this milestone)

- **Currency codes are checked for format only** (three uppercase letters), not ISO 4217 membership: `ABC` and `XXX` pass. No dependency was added; an explicit allowlist in the shared contract is the proposed fix (ADR 0003, open question 4).
- **Zero prices are rejected.** Free plans, free trials and discounts need their own representation at the application layer (subscription state, a discount record with evidence), not a 0.00 price.
- **Display is always 2 decimals**, including for currencies with 0 (JPY) or 3 (KWD, TND) minor-unit digits.

## Usage Analyzer (Milestone 2)

Summarizes **observed** app usage per service from daily summaries sent by hypothetical, user-authorized monitoring sources (for example a future Android collector). No collector exists yet; `UsageSource.TEST_FIXTURE` is for tests and demos.

### Inputs

- `DailyUsageSummary`: `event_id`, `source`, `device_id`, `service_id`, `day` (local date), `time_zone`, `observed_seconds` (int, 0–86,400), `day_coverage` (`FULL_DAY` / `PARTIAL_DAY`).
- `SourceCoverage`: for each (source, device), the device's time zone, the monitored service IDs, `monitoring_started_on`, `synced_through` and `revoked_on`. **This is metadata about what a source reports it monitored. It does not prove consent or device ownership; the backend checks authentication, ownership and consent.**
- `ObservationWindow(start, end, time_zone)`: inclusive, 1–366 days.
- `CoveragePolicy(policy_version, min_full_day_ratio)`: optional, explicit and versioned. There is no default threshold.

### Rules

- **Missing is not zero.** A day with no row is *missing* (unknown). A verified zero needs an explicit `0`-second `FULL_DAY` row. A `0` on a `PARTIAL_DAY` is not a verified zero. With no observations at all, totals and active-day counts are `None`.
- **Every window day falls in exactly one class** per device: active, verified zero, partial zero, missing (during monitoring but no row), or not monitored (before monitoring started, after the sync point, or on or after revocation).
- **No activity is accepted before `monitoring_started_on`, on or after `revoked_on`, or after `synced_through`.** Such rows are rejected, as are rows from unknown devices, rows for services the device doesn't monitor, and rows whose time zone differs from the device's.
- **Duplicates:** identical retries are counted once (`duplicates_ignored`). The same event ID with different content, or two event IDs for the same source, device, service and day, raises `ConflictingEventError`.
- **Cross-device totals:** `exact_seconds` is set only when exactness is established, meaning no day has activity on two devices and every device reports in the window's time zone. Otherwise only `lower_bound_seconds` and `upper_bound_seconds` are given, and `CROSS_DEVICE_TOTAL_UNCERTAIN` is set. All of these figures describe the **included observations**: rows whose device-local date falls in the window. They are never the user's real total. `observation_scope` says how those rows were selected:
  - `WINDOW_TIME_ZONE`: the rows are the activity inside the window.
  - `DEVICE_LOCAL_DATES` (status `TIME_ZONES_DIFFER`): some rows were selected by another zone's dates, so they may include activity just outside the window and miss activity just inside it, as seen in the window's zone.

  The definition and the assumptions are in the `analyzers/usage.py` docstring.
- **Identifiers (assumptions the backend must guarantee):**
  - `service_id` means the same service on every device and source. Rows are grouped by exact, case-sensitive string; package names and aliases aren't mapped.
  - Event IDs are unique across devices and sources.
  - A device is identified by its source and device ID together.
- **Time zones:** dates are local to each device's declared IANA-style zone name. **Validation is format-only.** Names are not checked against the IANA time-zone database, so a well-formed but nonexistent name such as `Foo/Bar` is accepted, while abbreviations and offsets (`GMT`, `CET`, `+01:00`) are rejected. Zones are compared by exact, case-sensitive name and never converted. A device in another zone gets per-device results with `TIME_ZONE_MISMATCH`, can't make coverage adequate, and makes cross-device figures bounds only.
- **Coverage:**
  - Each device's own state is preserved.
  - The service state is not the worst device state: a device revoked in the past doesn't invalidate a current, fresh device.
  - Days with no full-day evidence from any device in the window's zone are listed in `coverage_gaps`.
  - `ADEQUATE_FOR_WINDOW` requires an explicit `CoveragePolicy`; without one, the best state is `PARTIAL`.
- **No claims about payment or non-use.** No result field refers to payment, subscription state or non-use. Every service result carries `COVERAGE_LIMITED_TO_CONNECTED_DEVICES`.
- Results are frozen, hashable, versioned (`usage-v1`, plus the policy version), and don't depend on input order.

```python
from datetime import date
from fractions import Fraction
from fortis_ai.analyzers.usage import analyze_usage
from fortis_ai.schemas.usage import (
    CoveragePolicy, DailyUsageSummary, ObservationWindow, SourceCoverage, UsageSource,
)

tz = "Africa/Casablanca"
window = ObservationWindow(date(2026, 11, 1), date(2026, 11, 30), tz)
phone = SourceCoverage(UsageSource.TEST_FIXTURE, "phone-1", tz, {"canva"},
                       monitoring_started_on=date(2026, 10, 1), synced_through=date(2026, 11, 30))
rows = [DailyUsageSummary("e1", UsageSource.TEST_FIXTURE, "phone-1", "canva",
                          "2026-11-08", tz, 840, "FULL_DAY")]

report = analyze_usage(rows, [phone], window)
canva = report.service("canva")
canva.devices[0].active_days         # 1
canva.devices[0].missing_days        # 29: unknown, not zero
canva.coverage_state                 # CoverageState.PARTIAL (no policy given)
canva.cross_device.exact_seconds     # 840 (single device)
```

## Financial Analyzer usage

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

Stage 2 of ADR 0003: expose the analyzers through private FastAPI endpoints that only the backend calls. The backend stays responsible for authentication, device ownership and consent before any usage row reaches the analyzer. The current backend is the TypeScript/Fastify API in `backend/api`. JSON amounts will be decimal strings; `shared/contracts` still uses integer minor units, so the boundary needs a conversion until the contracts are reconciled.
