"""JSON contract of ``POST /v1/recommendations/generate`` (ARCHITECTURE.md §3.4, §11.2, ADR 0012).

Spring Boot sends what it already holds for one user's analysis run: the raw prices (same shape as
``/v1/value/assess``), the stored value assessments, the questionnaire answers (never notes), renewal dates
with their basis, verified price comparisons and, later, usage. This module only translates:

    JSON -> price -> monthly_equivalent() (the Financial Analyzer, run HERE: a cost is never taken from JSON)
         -> RecommendationItem -> agents.recommendation -> JSON

Per item the answer is ``VALIDATED`` (action + explanation the backend may store) or ``REJECTED`` (the backend
stores its deterministic template instead). The subscription ids stay between Spring Boot and this service.
"""

from __future__ import annotations

from datetime import date
from decimal import ROUND_HALF_UP, Decimal
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, StrictBool, model_validator

from fortis_ai.agents import recommendation as agent
from fortis_ai.analyzers.financial import monthly_equivalent
from fortis_ai.api.value_wire import PriceIn, QuestionnaireIn
from fortis_ai.policies import recommendation_rules as rules
from fortis_ai.schemas.money import InvalidMoneyError
from fortis_ai.schemas.value import ValueReason

SCHEMA_VERSION = "ai-api-v1"

_ID = Field(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$")
_AMOUNT = Field(pattern=r"^\d{1,12}(?:\.\d{1,4})?$")

Level = Literal["HIGH", "MODERATE", "LOW", "INSUFFICIENT_EVIDENCE"]
SubscriptionStateIn = Literal["UNKNOWN", "POSSIBLE", "LIKELY", "CONFIRMED_BILLING", "TRIAL", "PAYMENT_FAILED",
                              "PAUSED", "CANCELLATION_REQUESTED", "CANCELLED_CONFIRMED", "EXPIRED"]
ReasonIn = Literal[tuple(r.value for r in ValueReason)]  # type: ignore[valid-type]


class _Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


class AssessmentIn(_Strict):
    """The value assessment the backend stored for this run (from ``/v1/value/assess``). Never changed here."""

    level: Level
    evidence_quality: Literal["COMPLETE", "PARTIAL", "INSUFFICIENT"]
    provisional: bool
    usage_missing: bool
    policy_version: str = _ID
    reasons: list[ReasonIn] = Field(default_factory=list, max_length=20)


class RenewalIn(_Strict):
    next_renewal: date
    basis: Literal["STATED_ON_EVIDENCE", "USER_PROVIDED", "ESTIMATED"]


class PriceCheckIn(_Strict):
    """A verified, unexpired official price compared like for like (backend ``PriceComparison``).

    Only SAME / YOU_PAY_MORE / YOU_PAY_LESS: NOT_COMPARABLE, NO_MATCHING_PLAN and YOUR_PRICE_UNKNOWN are sent as null.
    """

    result: Literal["SAME", "YOU_PAY_MORE", "YOU_PAY_LESS"]
    official_plan: str = Field(min_length=1, max_length=60)
    official_amount: str = _AMOUNT
    currency: str = Field(pattern=r"^[A-Z]{3}$")
    billing_cycle: str = Field(pattern=r"^[A-Z_]{3,20}$")
    difference: str = _AMOUNT
    source_domain: str = Field(max_length=253, pattern=r"^(?:[a-z0-9-]{1,63}\.)+[a-z]{2,63}$")
    checked_on: date


class UsageIn(_Strict):
    """Optional until device usage is merged. ``active_days`` null = unknown, never zero."""

    active_days: int | None = Field(default=None, ge=0, le=366)
    window_days: int = Field(ge=1, le=366)
    coverage: Literal["UNKNOWN", "NONE_CONNECTED", "PARTIAL", "ADEQUATE_FOR_WINDOW", "STALE", "REVOKED"]


class ItemIn(_Strict):
    subscription_id: str = _ID
    merchant: str = Field(min_length=1, max_length=200)
    plan: str | None = Field(default=None, max_length=200)
    state: SubscriptionStateIn
    price: PriceIn
    assessment: AssessmentIn
    questionnaire: QuestionnaireIn | None = None
    renewal: RenewalIn | None = None
    price_check: PriceCheckIn | None = None
    usage: UsageIn | None = None

    @model_validator(mode="after")
    def _consistent(self) -> ItemIn:
        if self.price_check is not None:
            _check_comparison(self.price, self.price_check)
        if self.usage is not None and self.usage.active_days is not None \
                and self.usage.active_days > self.usage.window_days:
            raise ValueError("active_days exceeds window_days")
        return self


# The backend stores ANNUAL; the Financial Analyzer (and so ``price.billing_cycle``) calls it YEARLY.
_SAME_CYCLE = {"ANNUAL": "YEARLY"}


def _check_comparison(price: PriceIn, pc: PriceCheckIn) -> None:
    """The comparison must be the one the backend's ``PriceComparison`` computes from these exact prices.

    Otherwise the model would read two facts that contradict each other, and the validators trust ``result``.
    """
    if price.amount is None or price.currency is None:
        raise ValueError("price_check needs the user's price")
    if pc.currency != price.currency or _SAME_CYCLE.get(pc.billing_cycle, pc.billing_cycle) != price.billing_cycle:
        raise ValueError("price_check is not like for like")
    signed = (Decimal(price.amount) - Decimal(pc.official_amount)).quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)
    result = "SAME" if signed == 0 else "YOU_PAY_MORE" if signed > 0 else "YOU_PAY_LESS"
    if pc.result != result or Decimal(pc.difference) != abs(signed):
        raise ValueError("price_check does not match the prices")


class RecommendationGenerateRequest(_Strict):
    schema_version: Literal["ai-api-v1"]
    request_id: str = _ID
    as_of: date  # "today" in the user's time zone, as for /v1/analysis/run
    items: list[ItemIn] = Field(min_length=1, max_length=agent.MAX_ITEMS)
    # True only when ``items`` are ALL the user's subscriptions in this analysis run (one request, at most
    # MAX_ITEMS). False (the default): a batch of a larger set, or a follow-up about a few subscriptions. The
    # user's monthly total per currency is then never computed: it would be a partial sum (ARCHITECTURE.md §19.8).
    includes_all_subscriptions: StrictBool = False

    @model_validator(mode="after")
    def _unique(self) -> RecommendationGenerateRequest:
        if len({i.subscription_id for i in self.items}) != len(self.items):
            raise ValueError("duplicate subscription_id")
        if any(i.price_check is not None and i.price_check.checked_on > self.as_of for i in self.items):
            raise ValueError("price_check checked in the future")
        return self


class ItemOut(BaseModel):
    subscription_id: str
    status: Literal["VALIDATED", "REJECTED"]
    action: Literal["KEEP", "REVIEW"] | None
    explanation: str | None
    facts_used: list[str]
    allowed_actions: list[str]
    rejection_reasons: list[str]


class AgentOut(BaseModel):
    model_id: str
    prompt_version: str
    agent_version: str
    latency_ms: int


class RecommendationGenerateResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    rules_version: str = rules.RULES_VERSION
    items: list[ItemOut]
    agent: AgentOut


def to_items(request: RecommendationGenerateRequest) -> list[rules.RecommendationItem]:
    """Wire -> domain. Raises ``ValueError`` for a price the Financial Analyzer refuses (e.g. amount without currency)."""
    out: list[rules.RecommendationItem] = []
    for i in request.items:
        try:
            financial = monthly_equivalent(i.price.amount, i.price.currency, i.price.billing_cycle)
        except InvalidMoneyError as error:
            raise ValueError("invalid price") from error
        q = i.questionnaire
        pc = i.price_check
        out.append(rules.RecommendationItem(
            subscription_id=i.subscription_id,
            merchant=i.merchant,
            plan=i.plan,
            state=i.state,
            financial=financial,
            level=i.assessment.level,
            evidence_quality=i.assessment.evidence_quality,
            provisional=i.assessment.provisional,
            reasons=tuple(i.assessment.reasons),
            # Only the scores: response_id and questionnaire_version identify a record and never reach the model.
            questionnaire=None if q is None else {
                "importance": q.importance, "satisfaction": q.satisfaction, "affordability": q.affordability,
                "replaceability": q.replaceability, "purpose": q.purpose,
            },
            next_renewal=None if i.renewal is None else i.renewal.next_renewal,
            renewal_basis=None if i.renewal is None else i.renewal.basis,
            price_check=None if pc is None else rules.PriceCheck(
                pc.result, pc.official_plan, Decimal(pc.official_amount), pc.currency, pc.billing_cycle,
                Decimal(pc.difference), pc.source_domain, pc.checked_on),
            usage=None if i.usage is None else rules.UsageSummary(i.usage.active_days, i.usage.window_days,
                                                                   i.usage.coverage),
        ))
    return out


def to_response(request_id: str, result: agent.GenerationResult) -> RecommendationGenerateResponse:
    return RecommendationGenerateResponse(
        request_id=request_id,
        items=[ItemOut(subscription_id=o.subscription_id, status=o.status, action=o.action, explanation=o.explanation,
                       facts_used=list(o.facts_used), allowed_actions=list(o.allowed_actions),
                       rejection_reasons=list(o.rejection_reasons)) for o in result.items],
        agent=AgentOut(model_id=result.model, prompt_version=agent.PROMPT_VERSION,
                       agent_version=agent.AGENT_VERSION, latency_ms=result.latency_ms),
    )
