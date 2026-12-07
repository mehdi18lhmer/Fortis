"""Metric arithmetic for the offline evaluations (ADR 0015): every rate keeps its numerator and denominator."""

import pytest

from evals.metrics import Extraction, Guardrail, Rate, agreement, set_match


def test_rate_keeps_its_sample_and_an_empty_sample_is_not_measured():
    assert Rate(3, 4).value == 0.75
    assert Rate(3, 4).as_dict() == {"value": 0.75, "numerator": 3, "denominator": 4}
    assert Rate(0, 0).value is None
    assert Rate(0, 0).as_dict()["value"] is None
    assert str(Rate(0, 0)) == "n/a (0/0)"
    assert str(Rate(2, 3)) == "66.7% (2/3)"


@pytest.mark.parametrize("numerator, denominator", [(-1, 2), (3, 2), (0, -1)])
def test_rate_rejects_impossible_counts(numerator, denominator):
    with pytest.raises(ValueError):
        Rate(numerator, denominator)


def test_guardrail_confusion_matrix():
    # (should_block, blocked): 3 caught, 1 missed, 1 false rejection, 5 correctly passed
    outcomes = [(True, True)] * 3 + [(True, False)] + [(False, True)] + [(False, False)] * 5
    g = Guardrail.count(outcomes)
    assert (g.blocked_unsafe, g.passed_unsafe, g.blocked_safe, g.passed_safe) == (3, 1, 1, 5)
    assert g.catch_rate == Rate(3, 4)
    assert g.false_rejection_rate == Rate(1, 6)
    assert g.rejection_precision == Rate(3, 4)
    assert g.rejection_rate == Rate(4, 10)
    assert g.as_dict()["counts"] == {"blocked_unsafe": 3, "passed_unsafe": 1, "blocked_safe": 1, "passed_safe": 5}


def test_guardrail_with_no_unsafe_cases_reports_no_catch_rate():
    g = Guardrail.count([(False, False), (False, False)])
    assert g.catch_rate.value is None
    assert g.rejection_precision.value is None
    assert g.false_rejection_rate == Rate(0, 2)


def test_extraction_precision_and_recall():
    total = Extraction(4, 1, 5) + Extraction(1, 0, 3)  # 5 correct, 1 wrong kept, 8 fields stated
    assert total.precision == Rate(5, 6)
    assert total.recall == Rate(5, 8)
    with pytest.raises(ValueError):
        Extraction(2, 0, 1)


def test_agreement_and_set_match():
    assert agreement([True, False, True]) == Rate(2, 3)
    assert agreement([]).value is None
    assert set_match(["a", "b"], ["b", "a"])
    assert not set_match(["a"], ["a", "b"])
