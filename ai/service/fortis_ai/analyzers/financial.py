"""Financial Analyzer — Milestone 1: monthly/annual equivalents and per-currency totals.

Deterministic and pure: no I/O, no persistence, no currency conversion
(ARCHITECTURE.md §3, §6 schema rules, §19 rule 8; ADR 0003).

Equivalents are **estimates** derived from a billed amount and its cycle. They are
not billed amounts, and they are not savings.
"""

from __future__ import annotations

from collections.abc import Iterable, Mapping
from dataclasses import dataclass
from decimal import Decimal
from enum import Enum

from fortis_ai.schemas.money import (
    COMPUTE_CONTEXT,
    EXACT_CONTEXT,
    BillingCycle,
    parse_amount,
    parse_billing_cycle,
    parse_currency,
    to_display,
)
from fortis_ai.schemas.readonly import ReadOnlyDict

__all__ = [
    "ANALYZER_VERSION",
    "CurrencyTotal",
    "CurrencyTotals",
    "EquivalentStatus",
    "MonthlyEquivalent",
    "monthly_equivalent",
    "totals_by_currency",
]

#: Stored next to any persisted result so it can be traced to this logic (§6 schema rules).
ANALYZER_VERSION = "financial-v1"

#: Temporary default (ADR 0003): a year has 52 billing weeks.
WEEKS_PER_YEAR = Decimal(52)
MONTHS_PER_YEAR = Decimal(12)
MONTHS_PER_QUARTER = Decimal(3)
QUARTERS_PER_YEAR = Decimal(4)


class EquivalentStatus(str, Enum):
    COMPUTED = "COMPUTED"
    UNKNOWN_AMOUNT = "UNKNOWN_AMOUNT"
    UNKNOWN_BILLING_CYCLE = "UNKNOWN_BILLING_CYCLE"


_ASSUMPTIONS: dict[BillingCycle, str] = {
    BillingCycle.WEEKLY: (
        "Billed weekly: annual equivalent = amount x 52 weeks; monthly equivalent = annual / 12. "
        "52 weeks per year is a temporary default (ADR 0003)."
    ),
    BillingCycle.MONTHLY: "Billed monthly: monthly equivalent = amount; annual equivalent = amount x 12.",
    BillingCycle.QUARTERLY: "Billed quarterly: monthly equivalent = amount / 3; annual equivalent = amount x 4.",
    BillingCycle.YEARLY: "Billed yearly: monthly equivalent = amount / 12; annual equivalent = amount.",
}
_UNKNOWN_CYCLE_ASSUMPTION = "Billing cycle unknown: no monthly or annual equivalent is computed."
_UNKNOWN_AMOUNT_ASSUMPTION = "Amount unknown: no monthly or annual equivalent is computed."


@dataclass(frozen=True)
class MonthlyEquivalent:
    """A billed price with its derived equivalents.

    ``original_amount``, ``currency`` and ``billing_cycle`` are kept exactly as given.
    ``monthly_equivalent`` / ``annual_equivalent`` are full precision (not rounded);
    use the ``*_display`` properties for two-decimal display values.
    ``None`` means unknown, never zero.
    """

    original_amount: Decimal | None
    currency: str | None
    billing_cycle: BillingCycle
    monthly_equivalent: Decimal | None
    annual_equivalent: Decimal | None
    status: EquivalentStatus
    assumption: str
    analyzer_version: str = ANALYZER_VERSION

    @property
    def monthly_equivalent_display(self) -> Decimal | None:
        return to_display(self.monthly_equivalent)

    @property
    def annual_equivalent_display(self) -> Decimal | None:
        return to_display(self.annual_equivalent)


def monthly_equivalent(amount: object, currency: object, billing_cycle: object) -> MonthlyEquivalent:
    """Compute monthly and annual equivalents for one billed price.

    Args:
        amount: billed amount as ``Decimal``, ``int`` or decimal string, or ``None`` if unknown.
        currency: ISO 4217 code such as ``"MAD"``. Required when ``amount`` is known;
            may be ``None`` when the amount is unknown.
        billing_cycle: a ``BillingCycle`` or its name. Use ``"UNKNOWN"`` when not known.

    Returns:
        A ``MonthlyEquivalent``. If the amount or the cycle is unknown, both
        equivalents are ``None`` and the known inputs are still preserved.

    Raises:
        InvalidMoneyError: for invalid amounts, currencies or cycles.
    """
    cycle = parse_billing_cycle(billing_cycle)

    if amount is None:
        return MonthlyEquivalent(
            original_amount=None,
            currency=None if currency is None else parse_currency(currency),
            billing_cycle=cycle,
            monthly_equivalent=None,
            annual_equivalent=None,
            status=EquivalentStatus.UNKNOWN_AMOUNT,
            assumption=_UNKNOWN_AMOUNT_ASSUMPTION,
        )

    original = parse_amount(amount)
    code = parse_currency(currency)

    if cycle is BillingCycle.UNKNOWN:
        return MonthlyEquivalent(
            original_amount=original,
            currency=code,
            billing_cycle=cycle,
            monthly_equivalent=None,
            annual_equivalent=None,
            status=EquivalentStatus.UNKNOWN_BILLING_CYCLE,
            assumption=_UNKNOWN_CYCLE_ASSUMPTION,
        )

    # Explicit contexts (not the caller's thread context). Multiplications are exact
    # (EXACT_CONTEXT raises if not); only the divisions round, at 34 digits.
    # For every cycle, monthly == annual / 12 — totals_by_currency relies on this.
    if cycle is BillingCycle.WEEKLY:
        annual = EXACT_CONTEXT.multiply(original, WEEKS_PER_YEAR)
        monthly = COMPUTE_CONTEXT.divide(annual, MONTHS_PER_YEAR)
    elif cycle is BillingCycle.MONTHLY:
        monthly = original
        annual = EXACT_CONTEXT.multiply(original, MONTHS_PER_YEAR)
    elif cycle is BillingCycle.QUARTERLY:
        monthly = COMPUTE_CONTEXT.divide(original, MONTHS_PER_QUARTER)
        annual = EXACT_CONTEXT.multiply(original, QUARTERS_PER_YEAR)
    elif cycle is BillingCycle.YEARLY:
        monthly = COMPUTE_CONTEXT.divide(original, MONTHS_PER_YEAR)
        annual = original
    else:  # pragma: no cover — guards against a new enum member without a rule
        raise AssertionError(f"No equivalent rule for billing cycle {cycle}")

    return MonthlyEquivalent(
        original_amount=original,
        currency=code,
        billing_cycle=cycle,
        monthly_equivalent=monthly,
        annual_equivalent=annual,
        status=EquivalentStatus.COMPUTED,
        assumption=_ASSUMPTIONS[cycle],
    )


@dataclass(frozen=True)
class CurrencyTotal:
    """Sum of equivalents for one currency. Full precision; use ``*_display`` to show."""

    currency: str
    monthly_total: Decimal
    annual_total: Decimal
    subscription_count: int

    @property
    def monthly_total_display(self) -> Decimal:
        return to_display(self.monthly_total)  # type: ignore[return-value]

    @property
    def annual_total_display(self) -> Decimal:
        return to_display(self.annual_total)  # type: ignore[return-value]


@dataclass(frozen=True)
class CurrencyTotals:
    """Per-currency totals. Different currencies are never added together.

    ``excluded_unknown`` counts items with no computable equivalent (unknown amount
    or cycle). They are left out of every total — not counted as zero — so callers
    can say "N subscriptions are not included".

    ``by_currency`` is a **read-only dict** (``fortis_ai.schemas.readonly.ReadOnlyDict``),
    so a shared result can't be changed after creation. It is still a ``dict``: reads,
    ordered iteration, ``== {...}``, ``json.dumps``, ``dataclasses.asdict``,
    ``copy.deepcopy`` and ``pickle`` work as before; every write raises ``TypeError``.
    For JSON (e.g. the future FastAPI boundary), ``Decimal`` values still need an
    explicit encoding, such as a string, to keep their precision.

    Result objects are comparable (``==``) but **not guaranteed hashable**.
    """

    by_currency: Mapping[str, CurrencyTotal]
    excluded_unknown: int


def totals_by_currency(items: Iterable[MonthlyEquivalent]) -> CurrencyTotals:
    """Group monthly/annual equivalents by currency and sum each group separately.

    Rounding happens only in the ``*_display`` properties, so the displayed total
    is not a sum of rounded parts. Currencies appear in alphabetical order.

    How the monthly total is computed: annual equivalents are exact, so they are
    summed exactly and the monthly total is ``annual_total / 12`` — one division.
    This equals the sum of the items' monthly equivalents (each is annual / 12),
    but avoids adding up their 34-digit rounding errors, which could otherwise
    move an exact half-cent total (e.g. 0.435) below the boundary and display it
    one cent low (0.43 instead of 0.44).
    """
    annual: dict[str, Decimal] = {}
    counts: dict[str, int] = {}
    excluded = 0

    for item in items:
        if not isinstance(item, MonthlyEquivalent):
            raise TypeError(f"totals_by_currency expects MonthlyEquivalent items, got {type(item).__name__}.")
        if (
            item.status is not EquivalentStatus.COMPUTED
            or item.currency is None
            or item.monthly_equivalent is None
            or item.annual_equivalent is None
        ):
            excluded += 1
            continue
        code = item.currency
        annual[code] = EXACT_CONTEXT.add(annual.get(code, Decimal(0)), item.annual_equivalent)
        counts[code] = counts.get(code, 0) + 1

    by_currency: ReadOnlyDict[str, CurrencyTotal] = ReadOnlyDict({
        code: CurrencyTotal(
            currency=code,
            monthly_total=COMPUTE_CONTEXT.divide(annual[code], MONTHS_PER_YEAR),
            annual_total=annual[code],
            subscription_count=counts[code],
        )
        for code in sorted(annual)
    })
    return CurrencyTotals(by_currency=by_currency, excluded_unknown=excluded)
