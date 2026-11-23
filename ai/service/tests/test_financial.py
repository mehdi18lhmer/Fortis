"""Unit tests for the Financial Analyzer (Milestone 1).

Fixtures are synthetic (ARCHITECTURE.md §0 rule 9); amounts mirror the mobile demo data.
"""

from __future__ import annotations

import decimal
import math
import random
from decimal import Decimal
from fractions import Fraction

import pytest

from fortis_ai.analyzers.financial import (
    ANALYZER_VERSION,
    EquivalentStatus,
    MonthlyEquivalent,
    monthly_equivalent,
    totals_by_currency,
)
from fortis_ai.schemas.money import (
    COMPUTE_CONTEXT,
    MAX_AMOUNT,
    MAX_AMOUNT_STRING_LENGTH,
    BillingCycle,
    InvalidMoneyError,
    parse_amount,
    parse_currency,
    to_display,
)

D = Decimal

#: Exact rational months-per-cycle factors, independent of the Decimal implementation.
ANNUAL_FACTOR = {"WEEKLY": 52, "MONTHLY": 12, "QUARTERLY": 4, "YEARLY": 1}


def reference_display(value: Fraction) -> Decimal:
    """Exact ROUND_HALF_UP to cents using rational arithmetic (positive values)."""
    cents = math.floor(value * 100 + Fraction(1, 2))
    return D(cents).scaleb(-2)


def exact_div(a: int, b: int) -> Decimal:
    """Expected value at the analyzer's full working precision (34 digits), not Python's default 28."""
    return COMPUTE_CONTEXT.divide(D(a), D(b))


# --- billing cycles -------------------------------------------------------------------


def test_monthly_keeps_amount_and_multiplies_by_twelve():
    result = monthly_equivalent("110.00", "MAD", "MONTHLY")  # Canva Pro demo
    assert result.status is EquivalentStatus.COMPUTED
    assert result.original_amount == D("110.00")
    assert result.currency == "MAD"
    assert result.billing_cycle is BillingCycle.MONTHLY
    assert result.monthly_equivalent == D("110.00")
    assert result.annual_equivalent == D("1320.00")
    assert result.monthly_equivalent_display == D("110.00")
    assert result.annual_equivalent_display == D("1320.00")
    assert "monthly" in result.assumption.lower()
    assert result.analyzer_version == ANALYZER_VERSION


def test_yearly_divides_by_twelve():
    result = monthly_equivalent("1200", "MAD", BillingCycle.YEARLY)
    assert result.monthly_equivalent == D("100")
    assert result.annual_equivalent == D("1200")
    assert result.monthly_equivalent_display == D("100.00")
    assert "/ 12" in result.assumption


def test_weekly_uses_52_weeks_then_divides_by_twelve():
    result = monthly_equivalent("10", "EUR", "WEEKLY")
    assert result.annual_equivalent == D("520")
    # 520 / 12 = 43.333..., kept at full precision
    assert result.monthly_equivalent == exact_div(520, 12)
    assert result.monthly_equivalent != D("43.33")
    assert result.monthly_equivalent_display == D("43.33")
    assert "52 weeks" in result.assumption


def test_quarterly_divides_by_three_and_multiplies_by_four():
    result = monthly_equivalent("90.00", "USD", "QUARTERLY")
    assert result.monthly_equivalent == D("30.00")
    assert result.annual_equivalent == D("360.00")
    assert "/ 3" in result.assumption and "x 4" in result.assumption


def test_quarterly_non_terminating_division_is_not_rounded_internally():
    result = monthly_equivalent("100", "MAD", "QUARTERLY")
    assert result.monthly_equivalent == exact_div(100, 3)
    assert len(result.monthly_equivalent.as_tuple().digits) == COMPUTE_CONTEXT.prec
    assert result.monthly_equivalent_display == D("33.33")
    assert result.annual_equivalent == D("400")


# --- unknown values -------------------------------------------------------------------


def test_unknown_billing_cycle_preserves_inputs_and_computes_nothing():
    result = monthly_equivalent("260.00", "MAD", "UNKNOWN")
    assert result.status is EquivalentStatus.UNKNOWN_BILLING_CYCLE
    assert result.original_amount == D("260.00")
    assert result.currency == "MAD"
    assert result.billing_cycle is BillingCycle.UNKNOWN
    assert result.monthly_equivalent is None
    assert result.annual_equivalent is None
    assert result.monthly_equivalent_display is None
    assert result.annual_equivalent_display is None
    assert "unknown" in result.assumption.lower()


def test_unknown_amount_is_none_not_zero():
    result = monthly_equivalent(None, "MAD", "MONTHLY")
    assert result.status is EquivalentStatus.UNKNOWN_AMOUNT
    assert result.original_amount is None
    assert result.currency == "MAD"
    assert result.billing_cycle is BillingCycle.MONTHLY
    assert result.monthly_equivalent is None
    assert result.annual_equivalent is None


def test_unknown_amount_and_unknown_currency():
    result = monthly_equivalent(None, None, "UNKNOWN")
    assert result.status is EquivalentStatus.UNKNOWN_AMOUNT
    assert result.currency is None
    assert result.billing_cycle is BillingCycle.UNKNOWN


def test_none_billing_cycle_must_be_explicit_unknown():
    with pytest.raises(InvalidMoneyError, match="UNKNOWN"):
        monthly_equivalent("10", "MAD", None)


# --- rounding -------------------------------------------------------------------------


def test_display_rounding_is_half_up_not_bankers():
    # 0.30 / 12 = 0.025 exactly: HALF_UP -> 0.03 (HALF_EVEN would give 0.02)
    result = monthly_equivalent("0.30", "MAD", "YEARLY")
    assert result.monthly_equivalent == D("0.025")
    assert result.monthly_equivalent_display == D("0.03")


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        (D("10.005"), D("10.01")),
        (D("0.125"), D("0.13")),
        (D("43.334"), D("43.33")),
        (D("1.995"), D("2.00")),
        (D("110"), D("110.00")),
    ],
)
def test_to_display_half_up(value, expected):
    assert to_display(value) == expected


def test_to_display_keeps_unknown():
    assert to_display(None) is None


def test_original_amount_is_never_rounded():
    result = monthly_equivalent("9.999", "MAD", "MONTHLY")
    assert result.original_amount == D("9.999")
    assert result.monthly_equivalent == D("9.999")
    assert result.monthly_equivalent_display == D("10.00")


# --- invalid input --------------------------------------------------------------------


@pytest.mark.parametrize(
    "bad_amount",
    [
        110.0,  # float: inexact
        0.1,
        True,  # bool is an int subclass
        "-5",
        "0",
        "0.00",
        D("0"),
        D("-1"),
        -3,
        D("NaN"),
        D("sNaN"),
        D("Infinity"),
        "NaN",
        "Infinity",
        "1e3",  # exponent
        "1,320.50",  # thousands separator: extractor's job
        "110,00",  # comma decimal
        " 110",  # whitespace
        "110\n",
        "",
        "abc",
        "١١٠",  # Arabic-Indic digits
        [110],
        object(),
    ],
)
def test_invalid_amounts_are_rejected(bad_amount):
    with pytest.raises(InvalidMoneyError):
        monthly_equivalent(bad_amount, "MAD", "MONTHLY")


@pytest.mark.parametrize("good_amount", ["110", "110.00", 110, D("110.00")])
def test_valid_amount_forms(good_amount):
    assert parse_amount(good_amount) == D("110")


@pytest.mark.parametrize("bad_currency", ["mad", "MA", "MADD", " MAD", "", None, 504, "M4D"])
def test_invalid_currency_is_rejected_when_amount_known(bad_currency):
    with pytest.raises(InvalidMoneyError):
        monthly_equivalent("110", bad_currency, "MONTHLY")


@pytest.mark.parametrize("bad_cycle", ["monthly", "ANNUAL", "DAILY", "", 12])
def test_invalid_billing_cycle_is_rejected(bad_cycle):
    with pytest.raises(InvalidMoneyError):
        monthly_equivalent("110", "MAD", bad_cycle)


def test_result_is_immutable():
    result = monthly_equivalent("110", "MAD", "MONTHLY")
    with pytest.raises(AttributeError):
        result.monthly_equivalent = D("0")  # type: ignore[misc]


# --- totals by currency ---------------------------------------------------------------


def test_totals_never_mix_currencies():
    totals = totals_by_currency(
        [
            monthly_equivalent("110.00", "MAD", "MONTHLY"),
            monthly_equivalent("99.00", "MAD", "MONTHLY"),
            monthly_equivalent("120", "EUR", "YEARLY"),
            monthly_equivalent("9.99", "USD", "MONTHLY"),
        ]
    )
    assert list(totals.by_currency) == ["EUR", "MAD", "USD"]
    mad = totals.by_currency["MAD"]
    assert mad.monthly_total == D("209.00")
    assert mad.annual_total == D("2508.00")
    assert mad.subscription_count == 2
    assert totals.by_currency["EUR"].monthly_total == D("10")
    assert totals.by_currency["EUR"].annual_total == D("120")
    assert totals.by_currency["USD"].monthly_total_display == D("9.99")
    assert totals.excluded_unknown == 0


def test_totals_sum_full_precision_then_round_for_display():
    # Each yearly 100 is 8.333... per month; rounding each first would show 24.99.
    items = [monthly_equivalent("100", "MAD", "YEARLY") for _ in range(3)]
    assert sum(i.monthly_equivalent_display for i in items) == D("24.99")
    total = totals_by_currency(items).by_currency["MAD"]
    assert total.monthly_total_display == D("25.00")
    assert total.annual_total_display == D("300.00")


def test_totals_exclude_unknowns_instead_of_counting_zero():
    totals = totals_by_currency(
        [
            monthly_equivalent("110", "MAD", "MONTHLY"),
            monthly_equivalent("260", "MAD", "UNKNOWN"),
            monthly_equivalent(None, "MAD", "MONTHLY"),
            monthly_equivalent(None, None, "UNKNOWN"),
        ]
    )
    assert totals.by_currency["MAD"].monthly_total == D("110")
    assert totals.by_currency["MAD"].subscription_count == 1
    assert totals.excluded_unknown == 3


def test_totals_of_nothing_is_empty_not_zero():
    totals = totals_by_currency([])
    assert totals.by_currency == {}
    assert totals.excluded_unknown == 0


def test_totals_only_unknown_has_no_currency_entry():
    totals = totals_by_currency([monthly_equivalent("50", "EUR", "UNKNOWN")])
    assert totals.by_currency == {}
    assert totals.excluded_unknown == 1


def test_totals_reject_non_result_items():
    with pytest.raises(TypeError):
        totals_by_currency([{"currency": "MAD", "monthly_equivalent": D("1")}])  # type: ignore[list-item]


def test_totals_accept_any_iterable():
    totals = totals_by_currency(monthly_equivalent("10", "MAD", "MONTHLY") for _ in range(2))
    assert totals.by_currency["MAD"].monthly_total == D("20")
    assert totals.by_currency["MAD"].subscription_count == 2


def test_results_are_typed_value_objects():
    assert isinstance(monthly_equivalent("1", "MAD", "MONTHLY"), MonthlyEquivalent)


# === Quality pass (Milestone 1 review) ==================================================


# --- to_display: explicit context, large values ---------------------------------------


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        (D("999999999999.995"), D("1000000000000.00")),  # carry across all digits
        (D("51999999999999.9948"), D("51999999999999.99")),  # 52 x MAX_AMOUNT scale
        (D("123456789012345678901234567.125"), D("123456789012345678901234567.13")),  # 27 integer digits
    ],
)
def test_to_display_large_values(value, expected):
    # Regression: quantize() used the thread context (28 digits) and raised
    # InvalidOperation for values with 27+ integer digits.
    assert to_display(value) == expected


@pytest.mark.parametrize(
    "configure",
    [
        lambda c: setattr(c, "prec", 5),
        lambda c: setattr(c, "rounding", decimal.ROUND_DOWN),
        lambda c: c.traps.__setitem__(decimal.Inexact, True),
        lambda c: c.traps.__setitem__(decimal.Rounded, True),
    ],
    ids=["prec=5", "ROUND_DOWN", "trap-Inexact", "trap-Rounded"],
)
def test_results_do_not_depend_on_caller_decimal_context(configure):
    # Regression: to_display() raised under a low-precision or trapping caller context.
    expected_display = to_display(D("123456.785"))
    expected = monthly_equivalent("100", "MAD", "QUARTERLY")
    with decimal.localcontext() as ctx:
        configure(ctx)
        assert to_display(D("123456.785")) == expected_display == D("123456.79")
        assert to_display(D("10.005")) == D("10.01")
        result = monthly_equivalent("100", "MAD", "QUARTERLY")
        assert result == expected
        assert result.monthly_equivalent_display == D("33.33")
        total = totals_by_currency([monthly_equivalent(a, "MAD", "YEARLY") for a in ("1.00", "2.02", "2.20")])
        assert total.by_currency["MAD"].monthly_total_display == D("0.44")


def test_to_display_negative_rounds_half_away_from_zero():
    assert to_display(D("-0.125")) == D("-0.13")


@pytest.mark.parametrize("bad", [D("NaN"), D("Infinity"), D("-Infinity"), 1.5, "1.00", 1])
def test_to_display_rejects_non_finite_and_non_decimal(bad):
    with pytest.raises(InvalidMoneyError):
        to_display(bad)


def test_to_display_rejects_values_beyond_display_precision():
    with pytest.raises(InvalidMoneyError):
        to_display(D("1E+33"))


# --- input magnitude and precision limits ---------------------------------------------


@pytest.mark.parametrize("cycle", ["WEEKLY", "MONTHLY", "QUARTERLY", "YEARLY"])
def test_max_amount_is_computed_exactly_for_every_cycle(cycle):
    result = monthly_equivalent(MAX_AMOUNT, "MAD", cycle)
    assert Fraction(result.annual_equivalent) == Fraction(MAX_AMOUNT) * ANNUAL_FACTOR[cycle]
    exact_monthly = Fraction(MAX_AMOUNT) * ANNUAL_FACTOR[cycle] / 12
    assert result.monthly_equivalent_display == reference_display(exact_monthly)
    assert result.annual_equivalent_display is not None


@pytest.mark.parametrize(
    "too_big_or_too_precise",
    [
        "1000000000000",  # MAX_AMOUNT + 0.0001
        "999999999999.99991",
        "1" * 40,  # regression: was accepted and silently rounded to 34 digits
        D("1E+30"),  # regression: Decimal inputs bypassed all limits
        10**13,
        D("1E-30"),  # regression: tiny Decimal accepted
        "0.00001",
        D("0.12345"),
        "0" * (MAX_AMOUNT_STRING_LENGTH + 1),
        "1" + "0" * MAX_AMOUNT_STRING_LENGTH,
    ],
)
def test_out_of_range_amounts_are_rejected(too_big_or_too_precise):
    with pytest.raises(InvalidMoneyError):
        monthly_equivalent(too_big_or_too_precise, "MAD", "WEEKLY")


@pytest.mark.parametrize(
    ("value", "expected"),
    [
        ("0.0001", D("0.0001")),  # smallest accepted amount
        ("999999999999.9999", MAX_AMOUNT),
        ("110.000000", D("110")),  # trailing zeros are not extra precision
        (D("1E+2"), D("100")),  # exponent form of a Decimal is fine within limits
        ("0" * (MAX_AMOUNT_STRING_LENGTH - 1) + "1", D("1")),  # exactly at the length limit
    ],
)
def test_boundary_amounts_are_accepted(value, expected):
    assert parse_amount(value) == expected


def test_original_representation_is_preserved_within_limits():
    result = monthly_equivalent("110.000000", "MAD", "MONTHLY")
    assert str(result.original_amount) == "110.000000"


# --- totals: half-cent boundaries ------------------------------------------------------


def test_regression_totals_half_cent_is_not_displayed_one_cent_low():
    # 1.00 + 2.02 + 2.20 = 5.22 per year -> exactly 0.435 per month -> 0.44 (HALF_UP).
    # Summing three 34-digit-rounded monthly values gave 0.4349999...9 -> 0.43.
    items = [monthly_equivalent(a, "MAD", "YEARLY") for a in ("1.00", "2.02", "2.20")]
    total = totals_by_currency(items).by_currency["MAD"]
    assert total.monthly_total == D("0.435")
    assert total.monthly_total_display == D("0.44")
    assert total.annual_total == D("5.22")


def test_regression_totals_mixed_cycles_half_cent():
    # Found by randomized search: exact 44.915, previously displayed 44.91.
    items = [
        monthly_equivalent(a, "MAD", c)
        for a, c in [
            ("5.95", "WEEKLY"),
            ("27.24", "YEARLY"),
            ("22.23", "QUARTERLY"),
            ("2.34", "MONTHLY"),
            ("23.14", "YEARLY"),
            ("15.55", "QUARTERLY"),
        ]
    ]
    total = totals_by_currency(items).by_currency["MAD"]
    assert total.monthly_total == D("44.915")
    assert total.monthly_total_display == D("44.92")


@pytest.mark.parametrize("cycle", ["WEEKLY", "MONTHLY", "QUARTERLY", "YEARLY"])
def test_monthly_equivalent_equals_annual_over_twelve(cycle):
    # totals_by_currency relies on this identity holding for every cycle.
    for amount in ("0.0001", "0.01", "1.23", "99.99", "1234.5678", str(MAX_AMOUNT)):
        r = monthly_equivalent(amount, "MAD", cycle)
        assert r.monthly_equivalent == COMPUTE_CONTEXT.divide(r.annual_equivalent, D(12))


def _random_amount(rng: random.Random) -> str:
    scale = rng.choice([10, 1_000, 1_000_000, 10**12])
    places = rng.choice([0, 2, 2, 2, 3, 4])
    units = rng.randrange(1, scale * 10**places)
    return str(D(units).scaleb(-places))  # always < 10**12, so within MAX_AMOUNT


def test_displayed_values_match_exact_rational_arithmetic():
    # Seeded, deterministic: compares every display value with an exact Fraction reference.
    rng = random.Random(20261120)
    cycles = list(ANNUAL_FACTOR)
    for _ in range(3000):
        picks = [(_random_amount(rng), rng.choice(cycles)) for _ in range(rng.randint(1, 8))]
        items = [monthly_equivalent(a, "MAD", c) for a, c in picks]
        exact_annual = sum((Fraction(D(a)) * ANNUAL_FACTOR[c] for a, c in picks), Fraction(0))
        for item, (a, c) in zip(items, picks):
            assert item.monthly_equivalent_display == reference_display(Fraction(D(a)) * ANNUAL_FACTOR[c] / 12)
            assert item.annual_equivalent == D(a) * ANNUAL_FACTOR[c]
        total = totals_by_currency(items).by_currency["MAD"]
        assert Fraction(total.annual_total) == exact_annual
        assert total.monthly_total_display == reference_display(exact_annual / 12)
        assert total.annual_total_display == reference_display(exact_annual)


# --- documented behaviour: currency format only, zero price ---------------------------


@pytest.mark.parametrize("format_only", ["ABC", "XXX", "XTS"])
def test_currency_check_is_format_only_not_iso_membership(format_only):
    # Documented limitation: these are not spendable currencies but have the right shape.
    assert parse_currency(format_only) == format_only


def test_zero_price_is_rejected_with_pointer_to_application_layer():
    with pytest.raises(InvalidMoneyError, match="trials"):
        monthly_equivalent("0.00", "MAD", "MONTHLY")


# === review corrections: read-only totals =================================================


def _sample_totals():
    return totals_by_currency(
        [monthly_equivalent("110", "MAD", "MONTHLY"), monthly_equivalent("12", "USD", "MONTHLY")]
    )


@pytest.mark.parametrize(
    "mutate",
    [
        lambda m: m.__setitem__("EUR", None),
        lambda m: m.__delitem__("MAD"),
        lambda m: m.clear(),
        lambda m: m.pop("MAD"),
        lambda m: m.popitem(),
        lambda m: m.setdefault("EUR", None),
        lambda m: m.update({"EUR": None}),
    ],
)
def test_by_currency_is_read_only(mutate):
    totals = _sample_totals()
    with pytest.raises(TypeError, match="read-only"):
        mutate(totals.by_currency)
    assert list(totals.by_currency) == ["MAD", "USD"]


def test_by_currency_in_place_union_is_rejected():
    totals = _sample_totals()
    by_currency = totals.by_currency
    with pytest.raises(TypeError, match="read-only"):
        by_currency |= {"EUR": None}
    assert list(totals.by_currency) == ["MAD", "USD"]


def test_by_currency_keeps_ordinary_mapping_reads_and_equality():
    totals = _sample_totals()
    mad = totals.by_currency["MAD"]
    assert "MAD" in totals.by_currency and "EUR" not in totals.by_currency
    assert len(totals.by_currency) == 2 and list(totals.by_currency.items())[0] == ("MAD", mad)
    assert totals.by_currency.get("EUR") is None
    assert totals.by_currency == {"MAD": mad, "USD": totals.by_currency["USD"]}
    assert isinstance(totals.by_currency, dict)
    assert totals_by_currency([]).by_currency == {}
    assert _sample_totals() == totals  # value equality of the frozen result


def test_by_currency_supports_copy_pickle_and_json_conversion():
    import copy
    import dataclasses
    import json
    import pickle

    totals = _sample_totals()
    for clone in (copy.copy(totals), copy.deepcopy(totals), pickle.loads(pickle.dumps(totals))):
        assert clone == totals
        with pytest.raises(TypeError):
            clone.by_currency["EUR"] = None  # copies stay read-only
    as_json = json.loads(json.dumps(dataclasses.asdict(totals), default=str))
    assert as_json["by_currency"]["MAD"]["annual_total"] == "1320"  # Decimal kept exact as a string
