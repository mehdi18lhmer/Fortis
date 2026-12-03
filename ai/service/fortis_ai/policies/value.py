"""Milestone 5: conservative, internal-only draft value assessment.

The rubric is a review proposal, not an approved product policy. No score is a
probability or an objective measure of personal value. No action, cancellation,
database write, HTTP/model call, clock read or currency conversion happens here.

Rules and limitations are documented in ai/service/README.md (Milestone 5).
"""

from __future__ import annotations

from fortis_ai.analyzers.financial import EquivalentStatus
from fortis_ai.analyzers.usage import ObservationScope
from fortis_ai.schemas.usage import CoverageState
from fortis_ai.schemas.value import (
    Affordability, EvidenceQuality, InvalidValueInputError, QuestionnaireSnapshot,
    Replaceability, ValueAssessment, ValueAssessmentInputs, ValueAssessmentRequest,
    ValueLevel, ValueReason, ValueUsageSnapshot,
)

POLICY_VERSION = "value-v1-draft"
POLICY_STATUS = "DRAFT"
MIN_USAGE_WINDOW_DAYS = 28


def _usage_snapshot(request: ValueAssessmentRequest) -> ValueUsageSnapshot:
    report = request.usage
    if report is None:
        return ValueUsageSnapshot(request.service_id, None, None, None, CoverageState.UNKNOWN,
                                  None, None, None, None, None, None, (), (), ())
    service = report.service(request.service_id)
    cross = service.cross_device
    return ValueUsageSnapshot(
        service.service_id, report.analyzer_version, report.policy_version, report.window,
        service.coverage_state, service.full_day_ratio, cross.observation_scope,
        cross.exact_seconds, cross.lower_bound_seconds, cross.upper_bound_seconds,
        cross.active_days, service.limitations, service.evidence_event_ids, service.devices,
    )


def assess_value(request: ValueAssessmentRequest) -> ValueAssessment:
    """Assess typed analyzer outputs and answers using the fixed draft rule tree.

    Known cost plus all four core questionnaire answers are required for a label.
    Missing usage permits a provisional HIGH/MODERATE result. LOW additionally
    requires weak declared value, budget strain, easy replacement and adequately
    observed zero on connected devices over at least 28 fully observed days.
    """
    if not isinstance(request, ValueAssessmentRequest):
        raise InvalidValueInputError("assess_value requires a ValueAssessmentRequest.")

    q = request.questionnaire
    questionnaire = None if q is None else QuestionnaireSnapshot(
        q.response_id, q.questionnaire_version, q.importance, q.satisfaction,
        q.affordability, q.replaceability, q.purpose,
    )
    usage = _usage_snapshot(request)
    inputs = ValueAssessmentInputs(request.financial, questionnaire, usage)
    usage_missing = usage.lower_bound_seconds is None
    # The analyzer's service ratio is a union: one complete device can mask gaps
    # on another. This policy requires each relevant device to qualify separately.
    # Sources entirely outside the window remain in the snapshot as history.
    relevant_devices = () if usage.window is None else tuple(
        device for device in usage.devices
        if device.monitoring_started_on <= usage.window.end
        and (device.revoked_on is None or device.revoked_on > usage.window.start)
    )
    devices_complete = bool(relevant_devices) and all(
        device.coverage_state is CoverageState.ADEQUATE_FOR_WINDOW
        and device.time_zone_matches_window and device.full_day_ratio == 1
        for device in relevant_devices
    )
    full_window = (
        not usage_missing
        and devices_complete
        and usage.coverage is CoverageState.ADEQUATE_FOR_WINDOW
        and usage.coverage_policy_version is not None
        and usage.full_day_ratio == 1
        and usage.observation_scope is ObservationScope.WINDOW_TIME_ZONE
        and usage.window is not None
        and usage.window.days >= MIN_USAGE_WINDOW_DAYS
    )
    verified_zero = (
        full_window and usage.exact_seconds == 0
        and usage.lower_bound_seconds == 0 and usage.upper_bound_seconds == 0
    )

    reasons = [ValueReason.POLICY_DRAFT]
    cost_known = request.financial is not None and request.financial.status is EquivalentStatus.COMPUTED
    answers_complete = q is not None and all(
        answer is not None for answer in (q.importance, q.satisfaction, q.affordability, q.replaceability)
    )
    if not cost_known:
        reasons.append(ValueReason.COST_UNAVAILABLE)
    if q is None:
        reasons.append(ValueReason.QUESTIONNAIRE_MISSING)
    elif not answers_complete:
        reasons.append(ValueReason.QUESTIONNAIRE_INCOMPLETE)
    if usage_missing:
        reasons.append(ValueReason.USAGE_MISSING)
    elif not full_window:
        reasons.append(ValueReason.USAGE_COVERAGE_INSUFFICIENT)
    if usage.window is not None and usage.window.days < MIN_USAGE_WINDOW_DAYS:
        reasons.append(ValueReason.USAGE_WINDOW_TOO_SHORT)
    if request.usage is not None:
        reasons.append(ValueReason.COVERAGE_LIMITED_TO_CONNECTED_DEVICES)
    if verified_zero:
        reasons.append(ValueReason.VERIFIED_ZERO_OBSERVED_USAGE)
    if q is not None and q.affordability in (Affordability.STRETCH, Affordability.UNAFFORDABLE):
        reasons.append(ValueReason.BUDGET_STRAIN)

    if not cost_known or not answers_complete:
        level = ValueLevel.INSUFFICIENT_EVIDENCE
        quality = EvidenceQuality.INSUFFICIENT
    else:
        quality = EvidenceQuality.COMPLETE if full_window else EvidenceQuality.PARTIAL
        strong = (
            q.importance >= 4 and q.satisfaction >= 4
            and q.affordability in (Affordability.COMFORTABLE, Affordability.MANAGEABLE)
        )
        weak = (
            q.importance <= 2 and q.satisfaction <= 2
            and q.affordability in (Affordability.STRETCH, Affordability.UNAFFORDABLE)
            and q.replaceability is Replaceability.EASY
        )
        if strong:
            level = ValueLevel.HIGH
            reasons.append(ValueReason.STRONG_DECLARED_VALUE)
        elif weak and verified_zero:
            level = ValueLevel.LOW
            reasons.append(ValueReason.LOW_DECLARED_VALUE)
        else:
            level = ValueLevel.MODERATE
            if weak:
                reasons.append(ValueReason.LOW_DECLARED_VALUE)
            reasons.append(ValueReason.MIXED_VALUE_SIGNALS)

    return ValueAssessment(request.subscription_id, level, quality, usage_missing,
                           POLICY_VERSION, POLICY_STATUS, tuple(reasons), inputs)
