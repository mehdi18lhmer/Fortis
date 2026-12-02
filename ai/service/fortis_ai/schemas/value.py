"""Milestone 5 questionnaire and in-process value-policy contracts.

Enum values and nullable answers match questionnaire_responses in PostgreSQL.
Spring Boot must authorize every input and resolve the subscription/service mapping.
These objects perform structural validation, not authentication or consent checks.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from decimal import InvalidOperation
from enum import Enum
from fractions import Fraction

from fortis_ai.analyzers.financial import MonthlyEquivalent, monthly_equivalent
from fortis_ai.analyzers.usage import DeviceUsage, ObservationScope, UsageLimitation, UsageReport
from fortis_ai.schemas.money import InvalidMoneyError
from fortis_ai.schemas.usage import CoverageState, ObservationWindow


class InvalidValueInputError(ValueError):
    """Invalid typed input. Messages identify fields, never private questionnaire text."""


class Affordability(str, Enum):
    COMFORTABLE = "COMFORTABLE"
    MANAGEABLE = "MANAGEABLE"
    STRETCH = "STRETCH"
    UNAFFORDABLE = "UNAFFORDABLE"


class Replaceability(str, Enum):
    EASY = "EASY"
    MODERATE = "MODERATE"
    HARD = "HARD"


class QuestionnairePurpose(str, Enum):
    PERSONAL = "PERSONAL"
    HOUSEHOLD = "HOUSEHOLD"
    WORK = "WORK"
    STUDY = "STUDY"
    OTHER = "OTHER"


class ValueLevel(str, Enum):
    HIGH = "HIGH"
    MODERATE = "MODERATE"
    LOW = "LOW"
    INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE"


class EvidenceQuality(str, Enum):
    COMPLETE = "COMPLETE"
    PARTIAL = "PARTIAL"
    INSUFFICIENT = "INSUFFICIENT"


class ValueReason(str, Enum):
    POLICY_DRAFT = "POLICY_DRAFT"
    COST_UNAVAILABLE = "COST_UNAVAILABLE"
    QUESTIONNAIRE_MISSING = "QUESTIONNAIRE_MISSING"
    QUESTIONNAIRE_INCOMPLETE = "QUESTIONNAIRE_INCOMPLETE"
    USAGE_MISSING = "USAGE_MISSING"
    USAGE_COVERAGE_INSUFFICIENT = "USAGE_COVERAGE_INSUFFICIENT"
    USAGE_WINDOW_TOO_SHORT = "USAGE_WINDOW_TOO_SHORT"
    COVERAGE_LIMITED_TO_CONNECTED_DEVICES = "COVERAGE_LIMITED_TO_CONNECTED_DEVICES"
    VERIFIED_ZERO_OBSERVED_USAGE = "VERIFIED_ZERO_OBSERVED_USAGE"
    STRONG_DECLARED_VALUE = "STRONG_DECLARED_VALUE"
    LOW_DECLARED_VALUE = "LOW_DECLARED_VALUE"
    BUDGET_STRAIN = "BUDGET_STRAIN"
    MIXED_VALUE_SIGNALS = "MIXED_VALUE_SIGNALS"


def _id(name: str, value: object) -> None:
    if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9._:-]{1,128}", value):
        raise InvalidValueInputError(f"{name} must be a 1–128 character opaque identifier.")


@dataclass(frozen=True)
class QuestionnaireResponse:
    """One subscription's answers; None means unanswered, never a default score.

    Purpose is contextual. Notes are bounded, excluded from repr and from policy
    snapshots, and never interpreted by the policy or sent to a model here.
    """

    subscription_id: str
    questionnaire_version: str
    importance: int | None = None
    satisfaction: int | None = None
    affordability: Affordability | None = None
    replaceability: Replaceability | None = None
    purpose: QuestionnairePurpose | None = None
    notes: str | None = field(default=None, repr=False)
    response_id: str | None = None

    def __post_init__(self) -> None:
        _id("subscription_id", self.subscription_id)
        _id("questionnaire_version", self.questionnaire_version)
        if self.response_id is not None:
            _id("response_id", self.response_id)
        for name in ("importance", "satisfaction"):
            value = getattr(self, name)
            if value is not None and (type(value) is not int or not 1 <= value <= 5):
                raise InvalidValueInputError(f"{name} must be an integer from 1 to 5, or None.")
        for name, enum_type in (("affordability", Affordability), ("replaceability", Replaceability),
                                ("purpose", QuestionnairePurpose)):
            value = getattr(self, name)
            if value is not None:
                if not isinstance(value, (str, enum_type)):
                    raise InvalidValueInputError(f"{name} must use the questionnaire enum or be None.")
                try:
                    object.__setattr__(self, name, enum_type(value))
                except ValueError:
                    # Suppress the original exception: enum errors may echo private input.
                    raise InvalidValueInputError(f"{name} is not a supported questionnaire value.") from None
        if self.notes is not None and (not isinstance(self.notes, str) or len(self.notes) > 2000):
            raise InvalidValueInputError("notes must be text of at most 2000 characters, or None.")


@dataclass(frozen=True)
class ValueAssessmentRequest:
    """Authorized inputs for one subscription, using existing analyzer outputs.

    Usage service IDs are deliberately distinct from subscription IDs. If usage is
    supplied, the caller must provide an explicit mapping to a service in that report.
    Upstream analyzers validate raw usage; this boundary does not accept raw JSON.
    """

    subscription_id: str
    financial: MonthlyEquivalent | None = None
    questionnaire: QuestionnaireResponse | None = None
    usage: UsageReport | None = None
    service_id: str | None = None

    def __post_init__(self) -> None:
        _id("subscription_id", self.subscription_id)
        if self.financial is not None:
            if not isinstance(self.financial, MonthlyEquivalent):
                raise InvalidValueInputError("financial must be a MonthlyEquivalent or None.")
            try:
                canonical = monthly_equivalent(self.financial.original_amount, self.financial.currency,
                                               self.financial.billing_cycle)
                if self.financial != canonical:
                    raise InvalidValueInputError("financial must be an unchanged Financial Analyzer result.")
            except (InvalidMoneyError, InvalidOperation):
                raise InvalidValueInputError("financial contains an invalid analyzer result.") from None
        if self.questionnaire is not None:
            if not isinstance(self.questionnaire, QuestionnaireResponse):
                raise InvalidValueInputError("questionnaire must be a QuestionnaireResponse or None.")
            if self.questionnaire.subscription_id != self.subscription_id:
                raise InvalidValueInputError("questionnaire must refer to the assessed subscription.")
        if self.service_id is not None:
            _id("service_id", self.service_id)
        if self.usage is not None:
            if not isinstance(self.usage, UsageReport):
                raise InvalidValueInputError("usage must be a UsageReport or None.")
            if self.service_id is None:
                raise InvalidValueInputError("usage requires an explicit service_id mapping.")
            try:
                self.usage.service(self.service_id)
            except KeyError:
                raise InvalidValueInputError("service_id is absent from the usage report.") from None


@dataclass(frozen=True)
class QuestionnaireSnapshot:
    response_id: str | None
    questionnaire_version: str
    importance: int | None
    satisfaction: int | None
    affordability: Affordability | None
    replaceability: Replaceability | None
    purpose: QuestionnairePurpose | None


@dataclass(frozen=True)
class ValueUsageSnapshot:
    service_id: str | None
    analyzer_version: str | None
    coverage_policy_version: str | None
    window: ObservationWindow | None
    coverage: CoverageState
    full_day_ratio: Fraction | None
    observation_scope: ObservationScope | None
    exact_seconds: int | None
    lower_bound_seconds: int | None
    upper_bound_seconds: int | None
    active_days: int | None
    limitations: tuple[UsageLimitation, ...]
    evidence_event_ids: tuple[str, ...]
    devices: tuple[DeviceUsage, ...]


@dataclass(frozen=True)
class ValueAssessmentInputs:
    financial: MonthlyEquivalent | None
    questionnaire: QuestionnaireSnapshot | None
    usage: ValueUsageSnapshot


@dataclass(frozen=True)
class ValueAssessment:
    subscription_id: str
    level: ValueLevel
    evidence_quality: EvidenceQuality
    usage_missing: bool
    policy_version: str
    policy_status: str
    reasons: tuple[ValueReason, ...]
    inputs: ValueAssessmentInputs

    @property
    def provisional(self) -> bool:
        return self.level is not ValueLevel.INSUFFICIENT_EVIDENCE and self.evidence_quality is EvidenceQuality.PARTIAL
