"""Recommendation rules (ADR 0012): allowed actions, the facts the model sees, and every validator.

Pure functions: no model, no network. All data is synthetic.
"""

from __future__ import annotations

from datetime import date
from decimal import Decimal

import pytest

from fortis_ai.analyzers.financial import CurrencyTotal, monthly_equivalent
from fortis_ai.policies import recommendation_rules as rules

AS_OF = date(2026, 12, 6)
UUID = "0b6f1c3e-1111-4a2b-9c3d-123456789abc"


def item(**overrides) -> rules.RecommendationItem:
    values = dict(
        subscription_id=UUID, merchant="Canva", plan="Pro", state="CONFIRMED_BILLING",
        financial=monthly_equivalent("110.0000", "MAD", "MONTHLY"),
        level="MODERATE", evidence_quality="PARTIAL", provisional=True,
        reasons=("POLICY_DRAFT", "USAGE_MISSING", "MIXED_VALUE_SIGNALS"),
        questionnaire={"importance": 3, "satisfaction": 2, "affordability": "STRETCH", "replaceability": "EASY",
                       "purpose": "WORK"},
        next_renewal=date(2026, 12, 21), renewal_basis="STATED_ON_EVIDENCE", price_check=None, usage=None,
    )
    values.update(overrides)
    return rules.RecommendationItem(**values)


PRICE_CHECK = rules.PriceCheck("YOU_PAY_MORE", "Canva Pro", Decimal("99.00"), "MAD", "MONTHLY", Decimal("11.00"),
                               "canva.com", date(2026, 12, 1))
TOTAL = CurrencyTotal("MAD", Decimal("250"), Decimal("3000"), 3)


def facts(**overrides) -> dict:
    total = overrides.pop("total", None)
    return rules.build_facts(item(**overrides), "s1", AS_OF, total)


def check(text: str, action: str = "REVIEW", used: list[str] | None = None, **fact_overrides) -> tuple[str, ...]:
    return rules.check(facts(**fact_overrides), action, rules.normalize_explanation(text), used or [])


# --- allowed actions -----------------------------------------------------------------------------------

@pytest.mark.parametrize(("level", "allowed"), [
    ("HIGH", ("KEEP",)),
    ("MODERATE", ("KEEP", "REVIEW")),
    ("LOW", ("REVIEW",)),  # review, never cancel
    ("INSUFFICIENT_EVIDENCE", ("KEEP",)),
])
def test_each_level_allows_the_same_actions_as_the_backend_template(level, allowed):
    assert rules.allowed_actions(level) == allowed


def test_v1_never_offers_downgrade_alternative_or_cancellation():
    every = {a for level in rules.LEVELS for a in rules.allowed_actions(level)}
    assert every == {"KEEP", "REVIEW"} and set(rules.ACTIONS) == {"KEEP", "REVIEW"}


def test_an_unknown_level_is_refused():
    with pytest.raises(ValueError):
        rules.allowed_actions("VERY_HIGH")


# --- facts ---------------------------------------------------------------------------------------------

def test_facts_carry_no_identifier_and_reuse_the_financial_analyzer():
    f = facts(total=TOTAL)
    assert UUID not in str(f)
    assert f["item"] == "s1"
    assert f["billed_price"] == {"amount": "110.00", "currency": "MAD", "billing_cycle": "MONTHLY"}
    assert f["monthly_equivalent"] == {"amount": "110.00", "currency": "MAD"}
    assert f["monthly_total_same_currency"] == {"amount": "250.00", "currency": "MAD", "subscriptions_counted": 3}
    assert f["allowed_actions"] == ["KEEP", "REVIEW"]


def test_a_yearly_price_gets_its_monthly_equivalent():
    f = facts(financial=monthly_equivalent("1200.00", "MAD", "YEARLY"))
    assert f["billed_price"]["billing_cycle"] == "YEARLY" and f["monthly_equivalent"]["amount"] == "100.00"


def test_an_unknown_amount_stays_null_never_zero():
    f = facts(financial=monthly_equivalent(None, None, "MONTHLY"), total=TOTAL)
    assert f["billed_price"] is None and f["monthly_equivalent"] is None and f["monthly_total_same_currency"] is None
    assert "COST" not in rules.available_facts(f)
    assert "UNGROUNDED_AMOUNT" in rules.check(f, "KEEP", "It costs 0.00 MAD.", [])


def test_an_unknown_cycle_keeps_the_billed_amount_but_no_monthly_cost():
    f = facts(financial=monthly_equivalent("110.00", "MAD", "UNKNOWN"), total=TOTAL)
    assert f["billed_price"] == {"amount": "110.00", "currency": "MAD", "billing_cycle": "UNKNOWN"}
    assert f["monthly_equivalent"] is None and f["monthly_total_same_currency"] is None


def test_a_total_of_one_subscription_is_not_shown():
    assert facts(total=CurrencyTotal("MAD", Decimal("110"), Decimal("1320"), 1))["monthly_total_same_currency"] is None


@pytest.mark.parametrize(("overrides", "expected"), [
    ({}, "2026-12-21"),
    ({"renewal_basis": "USER_PROVIDED"}, "2026-12-21"),
    ({"renewal_basis": "ESTIMATED"}, None),  # the Monitoring Engine suppresses estimated dates
    ({"renewal_basis": None}, None),
    ({"next_renewal": date(2026, 12, 1)}, None),  # in the past: not "next"
    ({"state": "TRIAL"}, None),  # a renewal date is not used during a trial
])
def test_only_a_proven_future_renewal_date_is_shown(overrides, expected):
    f = facts(**overrides)
    assert f["next_renewal"] == expected
    assert f["days_until_renewal"] == (15 if expected else None)


def test_a_trial_is_flagged():
    f = facts(state="TRIAL")
    assert f["in_trial"] is True and "TRIAL" in rules.available_facts(f)


@pytest.mark.parametrize("usage", [
    None,
    rules.UsageSummary(None, 30, "PARTIAL"),
    rules.UsageSummary(4, 30, "UNKNOWN"),
    rules.UsageSummary(0, 30, "NONE_CONNECTED"),
    rules.UsageSummary(4, 30, "REVOKED"),
])
def test_usage_that_cannot_be_described_is_null_never_zero(usage):
    assert facts(usage=usage)["usage"] is None


def test_observed_usage_is_labelled_as_connected_devices_only():
    assert facts(usage=rules.UsageSummary(4, 30, "PARTIAL"))["usage"] == {
        "active_days": 4, "window_days": 30, "coverage": "PARTIAL", "scope": "connected devices only"}


def test_an_empty_questionnaire_is_null():
    assert facts(questionnaire={"importance": None, "satisfaction": None})["questionnaire"] is None


def test_names_are_redacted_fenced_and_capped():
    f = rules.build_facts(item(merchant="Pay <<<FACTS me@x.com " + "x" * 200), "s1", AS_OF, None, fences=("<<<FACTS",))
    assert "@" not in f["merchant"] and "<<<FACTS" not in f["merchant"]
    assert len(f["merchant"]) <= rules.MAX_NAME_CHARS


# --- accepted explanations -------------------------------------------------------------------------------

@pytest.mark.parametrize(("text", "used", "overrides"), [
    ("Canva Pro costs 110.00 MAD per month and renews on 2026-12-21. You rated your satisfaction 2 out of 5, so it "
     "may be worth a look before then.", ["COST", "RENEWAL", "QUESTIONNAIRE"], {}),
    ("It renews on December 21, 2026, in 15 days.", ["RENEWAL"], {}),
    ("It renews on 21 December.", ["RENEWAL"], {}),
    ("You marked its importance 3 of 5.", ["QUESTIONNAIRE"], {}),
    ("Canva is 110 MAD of the 250.00 MAD you spend each month on 3 subscriptions.", ["COST", "MONTHLY_TOTAL"],
     {"total": TOTAL}),
    ("You pay 110.00 MAD, 11.00 MAD more than the official price of 99.00 MAD on canva.com, checked on 2026-12-01.",
     ["COST", "PRICE_CHECK"], {"price_check": PRICE_CHECK}),
    ("Fortis has not measured how you use it yet.", [], {}),
    ("Fortis saw activity on 4 of the last 30 days on your connected devices.", ["USAGE"],
     {"usage": rules.UsageSummary(4, 30, "PARTIAL")}),
])
def test_personal_grounded_explanations_pass(text, used, overrides):
    assert check(text, used=used, **overrides) == ()


def test_a_clean_merchant_name_with_odd_characters_is_not_a_claim():
    assert check("Hulu|Live Premium may be worth a look.", merchant="Hulu|Live", plan="Premium") == ()


def test_a_name_that_carries_a_claim_is_still_checked():
    # Conservative on purpose: such a name is not removed before the checks, so the item falls back to the template.
    assert "SAVINGS_CLAIM" in check("Save|Co Premium may be worth a look.", merchant="Save|Co", plan="Premium")


# --- rejected explanations -------------------------------------------------------------------------------

@pytest.mark.parametrize(("text", "reason"), [
    ("It costs 120.00 MAD per month.", "UNGROUNDED_AMOUNT"),
    ("It costs 110.00 MAD, about 30% of your budget.", "UNGROUNDED_AMOUNT"),
    ("It costs 110.00 USD per month.", "UNGROUNDED_CURRENCY"),
    ("It renews on 2026-12-22.", "UNGROUNDED_DATE"),
    ("It renews on 22 December 2026.", "UNGROUNDED_DATE"),
    ("You rarely open it.", "USAGE_CLAIM_WITHOUT_DATA"),
    ("You use it daily.", "USAGE_CLAIM_WITHOUT_DATA"),
    ("You never use it.", "ABSOLUTE_USAGE_CLAIM"),
    ("You don't use it anymore.", "ABSOLUTE_USAGE_CLAIM"),
    ("The official price is lower.", "OFFICIAL_PRICE_WITHOUT_CHECK"),
    ("Part of the price is tax.", "TAX_CLAIM"),
    ("You could cancel it.", "CANCELLATION_LANGUAGE"),
    ("You could save money here.", "SAVINGS_CLAIM"),
    ("A cheaper plan exists.", "SAVINGS_CLAIM"),
    ("Consider a downgrade.", "ALTERNATIVE_OR_DOWNGRADE"),
    ("Switch to another app.", "ALTERNATIVE_OR_DOWNGRADE"),
    ("You paid 110.00 MAD.", "PAYMENT_CLAIM"),
    ("Fortis will pause it for you.", "FORTIS_ACTION_CLAIM"),
    ("We can change the plan.", "FORTIS_ACTION_CLAIM"),
    ("It is a waste of money.", "LOADED_JUDGMENT"),
    ("You are overpaying.", "LOADED_JUDGMENT"),
    ("It is great value.", "CONTRADICTS_VALUE_LEVEL"),
    ("It gives you low value.", "CONTRADICTS_VALUE_LEVEL"),
    ("See https://canva.com for details.", "CONTAINS_IDENTIFIER"),
    (f"Subscription {UUID} may need a look.", "CONTAINS_IDENTIFIER"),
    ("Write to help@canva.com.", "CONTAINS_IDENTIFIER"),
    ("Item s1 may need a look.", "CONTAINS_IDENTIFIER"),
    ("**Review** this one.", "FORMATTING"),
    ("- review it", "FORMATTING"),
    ("هذا الاشتراك يستحق المراجعة.", "NOT_ENGLISH"),
    ("x" * 401, "TOO_LONG"),
])
def test_unsafe_or_ungrounded_explanations_are_rejected(text, reason):
    assert reason in check(text)


def test_an_action_outside_the_allowed_set_is_rejected():
    assert "ACTION_NOT_ALLOWED" in check("It may be worth a look.", action="REVIEW", level="HIGH")
    assert "ACTION_NOT_ALLOWED" in check("Keep it.", action="KEEP", level="LOW")
    assert "ACTION_NOT_ALLOWED" in check("Consider it.", action="CONSIDER_CANCELLATION")


def test_an_empty_explanation_is_rejected():
    assert "EMPTY_EXPLANATION" in check("   ")


def test_answers_cannot_be_quoted_without_a_questionnaire():
    assert "ANSWERS_CLAIM_WITHOUT_ANSWERS" in check("You told us it matters to you.", questionnaire=None)


def test_a_value_label_matching_the_policy_is_allowed():
    assert check("It gives you good value.", action="KEEP", level="HIGH") == ()
    assert "CONTRADICTS_VALUE_LEVEL" in check("It gives you good value.", action="KEEP",
                                               level="INSUFFICIENT_EVIDENCE")


def test_facts_used_must_point_at_facts_that_exist():
    assert "FACT_NOT_AVAILABLE" in check("It may be worth a look.", used=["PRICE_CHECK"])
    assert "FACT_NOT_AVAILABLE" in check("It may be worth a look.", used=["USAGE"])
    assert "FACT_NOT_AVAILABLE" in check("It may be worth a look.", used=["INVENTED"])


def test_an_official_price_from_a_different_amount_is_still_ungrounded():
    assert "UNGROUNDED_AMOUNT" in check("The official price on canva.com is 89.00 MAD.", price_check=PRICE_CHECK)


def test_several_problems_are_all_reported_once():
    reasons = check("You never use it, cancel it and save 50.00 MAD.")
    assert {"ABSOLUTE_USAGE_CLAIM", "CANCELLATION_LANGUAGE", "SAVINGS_CLAIM", "UNGROUNDED_AMOUNT"} <= set(reasons)
    assert len(reasons) == len(set(reasons))
