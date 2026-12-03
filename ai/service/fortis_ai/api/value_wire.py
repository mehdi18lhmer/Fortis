"""JSON contract of ``POST /v1/value/assess`` (ARCHITECTURE.md §9, §11.2, §18 step 8).

The draft policy ``assess_value()`` (Milestone 5) is used unchanged. This module only translates:

    JSON -> price -> monthly_equivalent() (the Financial Analyzer, run HERE)
         -> QuestionnaireResponse -> ValueAssessmentRequest -> assess_value() -> JSON

Why the cost is recomputed here instead of accepted from the caller: the policy must consume an
unchanged Financial Analyzer result (``ValueAssessmentRequest`` checks this), so a computed cost
is never taken from JSON. Usage is not part of the first slice: every result is ``usage_missing``.

Questionnaire notes are not part of this contract at all: the policy does not score them and they
must not leave the backend (ai/service/README.md, Milestone 5).
"""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

from fortis_ai.analyzers.financial import MonthlyEquivalent, monthly_equivalent
from fortis_ai.policies.value import POLICY_STATUS, POLICY_VERSION, assess_value
from fortis_ai.schemas.money import InvalidMoneyError, to_display
from fortis_ai.schemas.value import QuestionnaireResponse, ValueAssessment, ValueAssessmentRequest

SCHEMA_VERSION = "ai-api-v1"
MAX_ITEMS = 1_000

_ID = Field(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$")


class _Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class PriceIn(_Strict):
    amount: str | None = Field(default=None, max_length=32)
    currency: str | None = Field(default=None, max_length=3)
    billing_cycle: Literal["WEEKLY", "MONTHLY", "QUARTERLY", "YEARLY", "UNKNOWN"] = "UNKNOWN"


class QuestionnaireIn(_Strict):
    response_id: str | None = _ID
    questionnaire_version: str = _ID
    importance: int | None = None
    satisfaction: int | None = None
    affordability: Literal["COMFORTABLE", "MANAGEABLE", "STRETCH", "UNAFFORDABLE"] | None = None
    replaceability: Literal["EASY", "MODERATE", "HARD"] | None = None
    purpose: Literal["PERSONAL", "HOUSEHOLD", "WORK", "STUDY", "OTHER"] | None = None


class ItemIn(_Strict):
    subscription_id: str = _ID
    price: PriceIn
    questionnaire: QuestionnaireIn | None = None


class ValueAssessRequest(_Strict):
    schema_version: Literal["ai-api-v1"]
    request_id: str = _ID
    items: list[ItemIn] = Field(max_length=MAX_ITEMS)


class FinancialOut(BaseModel):
    status: str
    currency: str | None
    billing_cycle: str
    monthly_equivalent_display: str | None


class AssessmentOut(BaseModel):
    subscription_id: str
    level: str
    evidence_quality: str
    usage_missing: bool
    provisional: bool
    policy_version: str
    policy_status: str
    reasons: list[str]
    #: None when the price could not be used at all (invalid input): the policy then saw no cost.
    financial: FinancialOut | None


class ValueAssessResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    policy_version: str = POLICY_VERSION
    policy_status: str = POLICY_STATUS
    assessments: list[AssessmentOut]


def _financial(price: PriceIn) -> MonthlyEquivalent | None:
    """The Financial Analyzer's own result, or None for an invalid price (then: COST_UNAVAILABLE)."""
    try:
        return monthly_equivalent(price.amount, price.currency, price.billing_cycle)
    except InvalidMoneyError:
        return None


def _assess(item: ItemIn) -> tuple[ValueAssessment, MonthlyEquivalent | None]:
    """Raises ValueError (InvalidValueInputError) for inputs the typed schema refuses."""
    financial = _financial(item.price)
    q = item.questionnaire
    questionnaire = None if q is None else QuestionnaireResponse(
        subscription_id=item.subscription_id,
        questionnaire_version=q.questionnaire_version,
        importance=q.importance,
        satisfaction=q.satisfaction,
        affordability=q.affordability,
        replaceability=q.replaceability,
        purpose=q.purpose,
        response_id=q.response_id,
    )
    request = ValueAssessmentRequest(subscription_id=item.subscription_id, financial=financial,
                                     questionnaire=questionnaire)
    return assess_value(request), financial


def assess(request: ValueAssessRequest) -> ValueAssessResponse:
    out: list[AssessmentOut] = []
    for item in request.items:
        result, financial = _assess(item)
        out.append(AssessmentOut(
            subscription_id=result.subscription_id,
            level=result.level.value,
            evidence_quality=result.evidence_quality.value,
            usage_missing=result.usage_missing,
            provisional=result.provisional,
            policy_version=result.policy_version,
            policy_status=result.policy_status,
            reasons=[r.value for r in result.reasons],
            financial=None if financial is None else FinancialOut(
                status=financial.status.value,
                currency=financial.currency,
                billing_cycle=financial.billing_cycle.value,
                monthly_equivalent_display=None if financial.monthly_equivalent is None
                else format(to_display(financial.monthly_equivalent), "f"),
            ),
        ))
    return ValueAssessResponse(request_id=request.request_id, assessments=out)
