"""Milestone 5: synthetic questionnaire and analyzer fixtures, no API or model calls."""

from dataclasses import FrozenInstanceError, asdict, replace
from datetime import date, timedelta
from decimal import Decimal, localcontext
from fractions import Fraction

import pytest

from fortis_ai.analyzers.financial import monthly_equivalent
from fortis_ai.analyzers.usage import analyze_usage
from fortis_ai.policies.value import assess_value
from fortis_ai.schemas.usage import (
    CoveragePolicy, CoverageState, DailyUsageSummary, DayCoverage,
    ObservationWindow, SourceCoverage, UsageSource,
)
from fortis_ai.schemas.value import (
    Affordability, EvidenceQuality, InvalidValueInputError, QuestionnairePurpose,
    QuestionnaireResponse, Replaceability, ValueAssessmentRequest, ValueLevel,
    ValueReason,
)


def answers(**changes):
    fields = dict(subscription_id="sub-1", questionnaire_version="questionnaire-v1",
                  response_id="answers-1", importance=5, satisfaction=4,
                  affordability="MANAGEABLE", replaceability="HARD", purpose="PERSONAL")
    fields.update(changes)
    return QuestionnaireResponse(**fields)


def usage_report(*, seconds=0, days=30, observed_days=None, full_day=True,
                 policy=True, min_ratio=Fraction(1), zone="UTC", reverse=False,
                 synced_days=None, revoked_day=None):
    start = date(2026, 10, 1)
    end = start + timedelta(days=days - 1)
    window = ObservationWindow(start, end, "UTC")
    observed_days = days if observed_days is None else observed_days
    synced_through = end if synced_days is None else start + timedelta(days=synced_days - 1)
    revoked_on = None if revoked_day is None else start + timedelta(days=revoked_day)
    coverage = SourceCoverage(UsageSource.TEST_FIXTURE, "device-1", zone,
                              frozenset({"service-1"}), start, synced_through, revoked_on)
    rows = [DailyUsageSummary(f"event-{i}", UsageSource.TEST_FIXTURE, "device-1", "service-1",
                              start + timedelta(days=i), zone, seconds,
                              DayCoverage.FULL_DAY if full_day else DayCoverage.PARTIAL_DAY)
            for i in range(observed_days)]
    if reverse:
        rows.reverse()
    return analyze_usage(rows, [coverage], window,
                         CoveragePolicy("coverage-fixture-v1", min_ratio) if policy else None)


def request(*, questionnaire=None, usage=None, **changes):
    fields = dict(subscription_id="sub-1", financial=monthly_equivalent("79.99", "MAD", "MONTHLY"),
                  questionnaire=answers() if questionnaire is None else questionnaire,
                  usage=usage, service_id="service-1" if usage is not None else None)
    fields.update(changes)
    return ValueAssessmentRequest(**fields)


def multi_device_report(secondary):
    start, end = date(2026, 10, 1), date(2026, 10, 30)
    window = ObservationWindow(start, end, "UTC")
    second_start, synced, revoked, zone = start, end, None, "UTC"
    count, day_coverage = 30, DayCoverage.FULL_DAY
    if secondary == "STALE":
        synced, count = start, 1
    elif secondary == "MISSING":
        count = 29
    elif secondary == "PARTIAL":
        day_coverage = DayCoverage.PARTIAL_DAY
    elif secondary == "WRONG_ZONE":
        zone = "Europe/Paris"
    elif secondary == "REVOKED":
        revoked, count = end, 29
    elif secondary == "HISTORICAL":
        second_start = start - timedelta(days=2)
        synced, revoked, count = start - timedelta(days=1), start, 0
    elif secondary == "FUTURE":
        second_start = synced = end + timedelta(days=1)
        count = 0
    sources = [
        SourceCoverage(UsageSource.TEST_FIXTURE, "device-1", "UTC", frozenset({"service-1"}), start, end),
        SourceCoverage(UsageSource.TEST_FIXTURE, "device-2", zone, frozenset({"service-1"}), second_start, synced, revoked),
    ]
    rows = [DailyUsageSummary(f"first-{i}", UsageSource.TEST_FIXTURE, "device-1", "service-1",
                              start + timedelta(days=i), "UTC", 0, DayCoverage.FULL_DAY)
            for i in range(30)]
    rows.extend(DailyUsageSummary(f"second-{i}", UsageSource.TEST_FIXTURE, "device-2", "service-1",
                                 start + timedelta(days=i), zone, 0, day_coverage)
                for i in range(count))
    return analyze_usage(rows, sources, window, CoveragePolicy("coverage-fixture-v1", Fraction(1)))


@pytest.mark.parametrize("field", ["importance", "satisfaction"])
@pytest.mark.parametrize("bad", [True, False, 0, 6, -1, 2.5, "3"])
def test_questionnaire_ratings_are_strict_integers_one_to_five(field, bad):
    with pytest.raises(InvalidValueInputError):
        answers(**{field: bad})


@pytest.mark.parametrize("field,bad", [
    ("affordability", "CHEAP"), ("affordability", True),
    ("replaceability", "easy"), ("purpose", "UNRESTRICTED"),
    ("subscription_id", ""), ("subscription_id", "other user"),
    ("questionnaire_version", ""), ("response_id", "x" * 129),
    ("notes", 3), ("notes", "x" * 2001),
])
def test_questionnaire_rejects_invalid_fields(field, bad):
    with pytest.raises(InvalidValueInputError):
        answers(**{field: bad})


def test_questionnaire_preserves_unanswered_fields_and_parses_database_enums():
    empty = QuestionnaireResponse("sub-1", "questionnaire-v1")
    assert empty.importance is None and empty.affordability is None
    response = answers(notes="x" * 2000)
    assert response.affordability is Affordability.MANAGEABLE
    assert response.replaceability is Replaceability.HARD
    assert response.purpose is QuestionnairePurpose.PERSONAL


def test_assessment_rejects_another_subscriptions_answers():
    with pytest.raises(InvalidValueInputError, match="subscription"):
        request(questionnaire=answers(subscription_id="sub-2"))


@pytest.mark.parametrize("field,bad", [
    ("subscription_id", ""), ("financial", {}), ("questionnaire", {}),
    ("usage", {}), ("service_id", "bad mapping"),
])
def test_assessment_requires_typed_inputs(field, bad):
    with pytest.raises(InvalidValueInputError):
        request(**{field: bad})


def test_usage_requires_an_explicit_existing_service_mapping():
    report = usage_report()
    for service_id in (None, "sub-1", "other-service"):
        with pytest.raises(InvalidValueInputError, match="service"):
            request(usage=report, service_id=service_id)


def test_forged_financial_result_cannot_supply_nan_or_wrong_equivalent():
    price = monthly_equivalent("79.99", "MAD", "MONTHLY")
    for changes in ({"monthly_equivalent": Decimal("NaN")}, {"monthly_equivalent": Decimal("1")},
                    {"original_amount": Decimal("-1")}, {"currency": "mad"}):
        with pytest.raises(InvalidValueInputError):
            request(financial=replace(price, **changes))


def test_high_value_uses_explicit_answers_and_cost_with_observed_usage():
    result = assess_value(request(usage=usage_report(seconds=600)))
    assert result.level is ValueLevel.HIGH
    assert result.evidence_quality is EvidenceQuality.COMPLETE
    assert result.usage_missing is False and result.provisional is False
    assert ValueReason.STRONG_DECLARED_VALUE in result.reasons
    assert result.inputs.financial.original_amount == Decimal("79.99")
    assert result.inputs.financial.currency == "MAD"
    assert result.inputs.usage.evidence_event_ids == tuple(sorted(f"event-{i}" for i in range(30)))


def test_high_value_with_missing_usage_is_provisional_and_never_invents_zero():
    result = assess_value(request())
    assert result.level is ValueLevel.HIGH
    assert result.evidence_quality is EvidenceQuality.PARTIAL
    assert result.usage_missing is True and result.provisional is True
    assert result.inputs.usage.exact_seconds is None
    assert result.inputs.usage.lower_bound_seconds is None
    assert result.inputs.usage.coverage is CoverageState.UNKNOWN
    assert ValueReason.USAGE_MISSING in result.reasons


@pytest.mark.parametrize("importance,satisfaction,affordability,level", [
    (4, 4, "COMFORTABLE", ValueLevel.HIGH),
    (4, 4, "MANAGEABLE", ValueLevel.HIGH),
    (3, 5, "MANAGEABLE", ValueLevel.MODERATE),
    (5, 3, "COMFORTABLE", ValueLevel.MODERATE),
    (5, 5, "STRETCH", ValueLevel.MODERATE),
    (5, 5, "UNAFFORDABLE", ValueLevel.MODERATE),
])
def test_high_value_thresholds_and_affordability_are_explicit(importance, satisfaction, affordability, level):
    q = answers(importance=importance, satisfaction=satisfaction, affordability=affordability)
    assert assess_value(request(questionnaire=q)).level is level


def test_low_value_requires_weak_answers_budget_strain_easy_replacement_and_verified_zero():
    q = answers(importance=2, satisfaction=2, affordability="STRETCH", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=usage_report()))
    assert result.level is ValueLevel.LOW
    assert result.evidence_quality is EvidenceQuality.COMPLETE
    assert result.usage_missing is False
    assert result.inputs.usage.exact_seconds == 0
    assert ValueReason.VERIFIED_ZERO_OBSERVED_USAGE in result.reasons


@pytest.mark.parametrize("report", [
    None, usage_report(observed_days=0), usage_report(observed_days=29),
    usage_report(full_day=False), usage_report(policy=False),
    usage_report(days=27), usage_report(zone="Europe/Paris"),
    usage_report(observed_days=24, min_ratio=Fraction(4, 5)),
])
def test_missing_partial_or_short_usage_cannot_create_a_low_label(report):
    q = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=report))
    assert result.level is ValueLevel.MODERATE
    assert result.evidence_quality is EvidenceQuality.PARTIAL
    assert ValueReason.VERIFIED_ZERO_OBSERVED_USAGE not in result.reasons


def test_twenty_eight_complete_zero_days_are_the_draft_boundary():
    q = answers(importance=2, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    assert assess_value(request(questionnaire=q, usage=usage_report(days=28))).level is ValueLevel.LOW


@pytest.mark.parametrize("report", [
    usage_report(observed_days=28, synced_days=28),
    usage_report(observed_days=28, revoked_day=28),
])
def test_stale_or_revoked_source_cannot_create_low_value(report):
    assert report.service("service-1").coverage_state in (CoverageState.STALE, CoverageState.REVOKED)
    q = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=report))
    assert result.level is ValueLevel.MODERATE
    assert result.evidence_quality is EvidenceQuality.PARTIAL
    assert result.inputs.usage.coverage == report.service("service-1").coverage_state


def test_disconnected_usage_retains_unknown_instead_of_zero():
    report = analyze_usage([], [], ObservationWindow(date(2026, 10, 1), date(2026, 10, 30), "UTC"),
                           service_ids=["service-1"])
    result = assess_value(request(usage=report))
    assert result.usage_missing is True
    assert result.inputs.usage.coverage is CoverageState.NONE_CONNECTED
    assert result.inputs.usage.exact_seconds is None
    assert result.inputs.usage.active_days is None


@pytest.mark.parametrize("secondary", ["STALE", "MISSING", "PARTIAL", "WRONG_ZONE", "REVOKED"])
def test_service_union_cannot_hide_incomplete_secondary_device(secondary):
    report = multi_device_report(secondary)
    if secondary == "STALE":
        assert report.service("service-1").coverage_state is CoverageState.ADEQUATE_FOR_WINDOW
        assert report.service("service-1").full_day_ratio == 1
    q = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=report))
    assert result.level is ValueLevel.MODERATE
    assert result.evidence_quality is EvidenceQuality.PARTIAL
    assert ValueReason.VERIFIED_ZERO_OBSERVED_USAGE not in result.reasons
    assert len(result.inputs.usage.devices) == 2


@pytest.mark.parametrize("secondary", ["HISTORICAL", "FUTURE"])
def test_devices_outside_window_remain_context_without_invalidating_current_sources(secondary):
    q = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=multi_device_report(secondary)))
    assert result.level is ValueLevel.LOW
    assert result.evidence_quality is EvidenceQuality.COMPLETE
    assert len(result.inputs.usage.devices) == 2
    assert result.inputs.usage.devices[1].device_id == "device-2"


@pytest.mark.parametrize("changes", [
    {"importance": 3}, {"satisfaction": 3}, {"affordability": "MANAGEABLE"},
    {"replaceability": "MODERATE"}, {"replaceability": "HARD"},
])
def test_each_low_value_gate_is_required(changes):
    fields = dict(importance=2, satisfaction=2, affordability="STRETCH", replaceability="EASY")
    fields.update(changes)
    assert assess_value(request(questionnaire=answers(**fields), usage=usage_report())).level is ValueLevel.MODERATE


def test_observed_activity_blocks_the_low_label_even_with_weak_answers():
    q = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = assess_value(request(questionnaire=q, usage=usage_report(seconds=1)))
    assert result.level is ValueLevel.MODERATE
    assert result.usage_missing is False


def test_zero_on_monitored_devices_does_not_override_strong_declared_value():
    result = assess_value(request(questionnaire=answers(purpose="HOUSEHOLD"), usage=usage_report()))
    assert result.level is ValueLevel.HIGH
    assert ValueReason.COVERAGE_LIMITED_TO_CONNECTED_DEVICES in result.reasons


@pytest.mark.parametrize("field", ["importance", "satisfaction", "affordability", "replaceability"])
def test_missing_required_answer_is_insufficient_not_low(field):
    result = assess_value(request(questionnaire=answers(**{field: None}), usage=usage_report()))
    assert result.level is ValueLevel.INSUFFICIENT_EVIDENCE
    assert result.evidence_quality is EvidenceQuality.INSUFFICIENT
    assert ValueReason.QUESTIONNAIRE_INCOMPLETE in result.reasons


def test_no_questionnaire_is_insufficient_even_with_complete_usage():
    data = ValueAssessmentRequest("sub-1", financial=monthly_equivalent("10", "EUR", "MONTHLY"),
                                  usage=usage_report(), service_id="service-1")
    result = assess_value(data)
    assert result.level is ValueLevel.INSUFFICIENT_EVIDENCE
    assert ValueReason.QUESTIONNAIRE_MISSING in result.reasons


@pytest.mark.parametrize("financial", [None, monthly_equivalent(None, None, "UNKNOWN"),
                                     monthly_equivalent("10", "MAD", "UNKNOWN")])
def test_unknown_cost_cannot_be_classified_or_treated_as_free(financial):
    result = assess_value(request(financial=financial, usage=usage_report()))
    assert result.level is ValueLevel.INSUFFICIENT_EVIDENCE
    assert ValueReason.COST_UNAVAILABLE in result.reasons
    assert result.inputs.financial == financial


def test_no_evidence_returns_explicit_insufficient_result():
    result = assess_value(ValueAssessmentRequest("sub-1"))
    assert result.level is ValueLevel.INSUFFICIENT_EVIDENCE
    assert result.usage_missing is True
    assert ValueReason.COST_UNAVAILABLE in result.reasons
    assert ValueReason.QUESTIONNAIRE_MISSING in result.reasons


def test_partial_zero_is_observed_but_not_verified_zero():
    result = assess_value(request(usage=usage_report(full_day=False)))
    assert result.usage_missing is False
    assert result.evidence_quality is EvidenceQuality.PARTIAL
    assert ValueReason.VERIFIED_ZERO_OBSERVED_USAGE not in result.reasons


def test_draft_versions_and_input_provenance_are_preserved_without_free_text_notes():
    note = "Private user context that must not appear in the assessment snapshot"
    result = assess_value(request(questionnaire=answers(notes=note), usage=usage_report(seconds=60)))
    assert result.policy_version == "value-v1-draft"
    assert result.policy_status == "DRAFT"
    assert result.inputs.questionnaire.response_id == "answers-1"
    assert result.inputs.questionnaire.questionnaire_version == "questionnaire-v1"
    assert result.inputs.usage.analyzer_version == "usage-v1"
    assert result.inputs.usage.coverage_policy_version == "coverage-fixture-v1"
    assert note not in repr(result)
    assert "notes" not in asdict(result.inputs.questionnaire)


def test_policy_is_deterministic_and_independent_of_decimal_context_and_event_order():
    data = request(usage=usage_report(seconds=60))
    before = asdict(data)
    first = assess_value(data)
    with localcontext() as context:
        context.prec = 2
        second = assess_value(data)
    assert first == second == assess_value(request(usage=usage_report(seconds=60, reverse=True)))
    assert asdict(data) == before
    with pytest.raises(FrozenInstanceError):
        first.level = ValueLevel.LOW
    with pytest.raises(FrozenInstanceError):
        data.questionnaire.importance = 1


def test_policy_rejects_untyped_requests():
    with pytest.raises(InvalidValueInputError):
        assess_value({"subscription_id": "sub-1"})
