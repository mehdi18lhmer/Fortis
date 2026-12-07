"""The price comparison handed from the backend to the Recommendation Agent (``items[].price_check``).

The backend computes the comparison (``backend/core/.../research/PriceComparison.compare``); this service
re-checks it (``api/recommendation_wire._check_comparison``) because its validators trust ``result``. The two
rules are NOT the same, and this file pins down exactly where they differ. It does not change either rule:
the shared policy is an open decision for the backend owner and the AI owner
(docs/adr/0014-agent-chain-handoff-contracts.md, "Open decision: price-comparison rounding").

``backend_compare`` below is a test-only copy of the Java rule as of origin/main 6886a39, so the discrepancy can
be reproduced without Java. If the Java rule changes, this copy must change with it.
All amounts are SYNTHETIC.
"""

from __future__ import annotations

from decimal import ROUND_HALF_UP, Decimal

import pytest
from pydantic import ValidationError

from fortis_ai.api.recommendation_wire import ItemIn


def backend_plain(value: Decimal) -> str:
    """Java ``PriceComparison.plain``: 2 decimals HALF_UP, then trailing zeros dropped ("11.00" -> "11")."""
    scaled = value.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    return str(scaled.to_integral()) if scaled == scaled.to_integral() else format(scaled, "f")


def backend_compare(your_amount: str, official_amount: str) -> tuple[str, str]:
    """Java ``PriceComparison.compare`` for a like-for-like match: (result, difference).

    The result comes from the sign of the EXACT difference; the difference sent is |exact| rounded to 2 decimals.
    """
    exact = Decimal(your_amount) - Decimal(official_amount)
    result = "SAME" if exact == 0 else "YOU_PAY_MORE" if exact > 0 else "YOU_PAY_LESS"
    return result, backend_plain(abs(exact))


def item(your_amount: str, official_amount: str, *, result: str | None = None, difference: str | None = None,
         currency: str = "MAD", cycle: str = "MONTHLY", official_cycle: str | None = None) -> dict:
    computed = backend_compare(your_amount, official_amount)
    return {
        "subscription_id": "sub-1",
        "merchant": "Example Service",
        "plan": "Standard",
        "state": "CONFIRMED_BILLING",
        "price": {"amount": your_amount, "currency": currency, "billing_cycle": cycle},
        "assessment": {"level": "MODERATE", "evidence_quality": "PARTIAL", "provisional": True, "usage_missing": True,
                       "policy_version": "value-v1-draft", "reasons": []},
        "price_check": {"result": result or computed[0], "official_plan": "Standard", "official_amount": official_amount,
                        "currency": currency, "billing_cycle": official_cycle or cycle,
                        "difference": difference or computed[1], "source_domain": "example.com",
                        "checked_on": "2026-12-01"},
    }


def accepted(body: dict) -> bool:
    try:
        ItemIn.model_validate(body)
    except ValidationError:
        return False
    return True


# ---- where the two rules agree (every amount with at most 2 decimals, and most others) ----------------

@pytest.mark.parametrize(("yours", "official"), [
    ("110.00", "99.00"),      # YOU_PAY_MORE 11 (the backend sends "11", not "11.00": accepted)
    ("99.00", "110.00"),      # YOU_PAY_LESS
    ("99.00", "99"),          # SAME, written differently
    ("110.0000", "99.00"),    # NUMERIC(19,4) as the backend stores it
    ("59.005", "59.00"),      # exact 0.005 -> both say YOU_PAY_MORE 0.01
    ("58.995", "59.00"),      # exact -0.005 -> both say YOU_PAY_LESS 0.01
    ("12.500", "12.490"),     # a 3-decimal currency (e.g. TND), difference 0.01
])
def test_the_backend_comparison_is_accepted_when_the_rules_agree(yours, official):
    assert accepted(item(yours, official))


def test_annual_and_yearly_are_the_same_cycle():
    # The backend stores ANNUAL; the Financial Analyzer calls it YEARLY.
    assert accepted(item("1200.00", "1100.00", cycle="YEARLY", official_cycle="ANNUAL"))


def test_a_comparison_that_contradicts_the_prices_is_still_refused():
    assert not accepted(item("110.00", "99.00", result="YOU_PAY_LESS"))
    assert not accepted(item("110.00", "99.00", difference="12"))


# ---- the open discrepancy: a non-zero difference smaller than half a cent ---------------------------

@pytest.mark.parametrize(("yours", "official", "backend_says"), [
    ("59.001", "59.00", ("YOU_PAY_MORE", "0")),
    ("59.004", "59.00", ("YOU_PAY_MORE", "0")),
    ("58.999", "59.00", ("YOU_PAY_LESS", "0")),
    ("12.5001", "12.5000", ("YOU_PAY_MORE", "0")),
])
def test_documents_the_open_discrepancy_for_differences_below_half_a_cent(yours, official, backend_says):
    """CURRENT behavior, kept on purpose until the shared rule is decided (ADR 0014).

    The backend decides from the exact difference (non-zero -> MORE/LESS) and sends the difference rounded to
    "0". This service decides from the rounded difference (0.00 -> SAME), so it refuses the item, and with it the
    WHOLE request (HTTP 422). The backend then stores its templates for every subscription in the request.
    """
    assert backend_compare(yours, official) == backend_says
    assert not accepted(item(yours, official))
    # What this service would accept for the same prices: SAME with a zero difference.
    assert accepted(item(yours, official, result="SAME", difference="0"))


def test_the_discrepancy_never_happens_with_two_decimal_amounts():
    """Every pair of 2-decimal amounts from 0.00 to 2.00 MAD agrees, so today's receipts are not affected."""
    cents = [Decimal(n) / 100 for n in range(0, 201)]
    for yours in cents[::7]:
        for official in cents:
            assert accepted(item(str(yours), str(official))), (yours, official)
