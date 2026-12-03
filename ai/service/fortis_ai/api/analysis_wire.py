"""JSON contract of ``POST /v1/analysis/run`` (ARCHITECTURE.md §11.2, §18 step 6).

The analyzers themselves are unchanged. This module only translates:

    JSON request --(pydantic)--> AnalysisRequest --run_analysis()--> AnalysisResult --> JSON response

Wire rules (§11.3, §20): money is a **decimal string** (never a float), ``null`` is unknown
(never 0), dates are ``YYYY-MM-DD``, enums are their names. Full-precision equivalents are sent
with a 2-decimal ``*_display`` twin, so Java never has to round.

Only Financial and Monitoring are exposed for now; Usage is not part of the first slice.
"""

from __future__ import annotations

from datetime import date
from decimal import Decimal
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field

from fortis_ai.analyzers.financial import CurrencyTotal
from fortis_ai.analyzers.monitoring import MonitoringReport
from fortis_ai.orchestration.analysis import (
    AnalysisResult,
    ComponentResult,
    ComponentStatus,
    FinancialOutput,
)
from fortis_ai.schemas.money import to_display
from fortis_ai.schemas.monitoring import AlertPreferences, ReminderRecord, SubscriptionSchedule
from fortis_ai.schemas.orchestration import AnalysisRequest, MonitoringInput, PriceInput

SCHEMA_VERSION = "ai-api-v1"

_ID = Field(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$")


class _Strict(BaseModel):
    model_config = ConfigDict(extra="forbid")


# --- request --------------------------------------------------------------------------------


class PriceIn(_Strict):
    subscription_id: str = _ID
    amount: str | None = Field(default=None, max_length=32)
    currency: str | None = Field(default=None, max_length=3)
    billing_cycle: Literal["WEEKLY", "MONTHLY", "QUARTERLY", "YEARLY", "UNKNOWN"] = "UNKNOWN"


class PreferencesIn(_Strict):
    preference_version: str = _ID
    time_zone: str = Field(min_length=1, max_length=64)
    renewal_lead_days: list[int] = Field(max_length=10)
    trial_lead_days: list[int] = Field(max_length=10)
    allow_estimated_dates: bool = False


class ScheduleIn(_Strict):
    subscription_id: str = _ID
    state: str = Field(min_length=1, max_length=32)
    next_renewal_on: date | None = None
    renewal_date_basis: str = "UNKNOWN"
    trial_ends_on: date | None = None
    trial_date_basis: str = "UNKNOWN"
    billing_date_time_zone: str | None = Field(default=None, max_length=64)
    evidence_refs: list[str] = Field(default_factory=list, max_length=50)


class HistoryIn(_Strict):
    subscription_id: str = _ID
    kind: Literal["RENEWAL_UPCOMING", "TRIAL_ENDING"]
    target_date: date
    lead_days: int
    delivery_status: Literal["QUEUED", "DELIVERED"]


class MonitoringIn(_Strict):
    preferences: PreferencesIn
    schedules: list[ScheduleIn] = Field(max_length=1_000)
    history: list[HistoryIn] = Field(default_factory=list, max_length=10_000)


class AnalysisRunRequest(_Strict):
    schema_version: Literal["ai-api-v1"]
    request_id: str = _ID
    user_ref: str = _ID
    as_of: date
    time_zone: str = Field(min_length=1, max_length=64)
    prices: list[PriceIn] | None = Field(default=None, max_length=1_000)
    monitoring: MonitoringIn | None = None

    def to_domain(self) -> AnalysisRequest:
        """Build the existing, self-validating request types. They raise on invalid input."""
        prices = None
        if self.prices is not None:
            prices = tuple(PriceInput(p.subscription_id, p.amount, p.currency, p.billing_cycle) for p in self.prices)
        monitoring = None
        if self.monitoring is not None:
            m = self.monitoring
            monitoring = MonitoringInput(
                schedules=tuple(
                    SubscriptionSchedule(
                        subscription_id=s.subscription_id,
                        state=s.state,
                        next_renewal_on=s.next_renewal_on,
                        renewal_date_basis=s.renewal_date_basis,
                        trial_ends_on=s.trial_ends_on,
                        trial_date_basis=s.trial_date_basis,
                        billing_date_time_zone=s.billing_date_time_zone,
                        evidence_refs=tuple(s.evidence_refs),
                    )
                    for s in m.schedules
                ),
                preferences=AlertPreferences(
                    preference_version=m.preferences.preference_version,
                    time_zone=m.preferences.time_zone,
                    renewal_lead_days=tuple(m.preferences.renewal_lead_days),
                    trial_lead_days=tuple(m.preferences.trial_lead_days),
                    allow_estimated_dates=m.preferences.allow_estimated_dates,
                ),
                history=tuple(
                    ReminderRecord(h.subscription_id, h.kind, h.target_date, h.lead_days, h.delivery_status)
                    for h in m.history
                ),
            )
        return AnalysisRequest(
            request_id=self.request_id,
            user_ref=self.user_ref,
            as_of=self.as_of,
            time_zone=self.time_zone,
            prices=prices,
            monitoring=monitoring,
        )


# --- response -------------------------------------------------------------------------------


def _money(value: Decimal | None) -> str | None:
    return None if value is None else format(value, "f")


def _display(value: Decimal | None) -> str | None:
    return _money(to_display(value))


class ErrorOut(BaseModel):
    code: str
    item_id: str | None


class FinancialItemOut(BaseModel):
    subscription_id: str
    #: COMPUTED, UNKNOWN_AMOUNT, UNKNOWN_BILLING_CYCLE, or INVALID (see error_code)
    status: str
    original_amount: str | None
    currency: str | None
    billing_cycle: str | None
    monthly_equivalent: str | None
    monthly_equivalent_display: str | None
    annual_equivalent: str | None
    annual_equivalent_display: str | None
    assumption: str | None
    error_code: str | None


class CurrencyTotalOut(BaseModel):
    currency: str
    monthly_total: str
    monthly_total_display: str
    annual_total: str
    annual_total_display: str
    subscription_count: int


class FinancialOut(BaseModel):
    status: str
    component_version: str | None
    errors: list[ErrorOut]
    items: list[FinancialItemOut]
    totals: list[CurrencyTotalOut]
    excluded_unknown: int
    totals_complete: bool


class CandidateOut(BaseModel):
    subscription_id: str
    kind: str
    target_date: date
    lead_days: int
    fire_on: date
    notify_on: date
    days_until: int
    is_catch_up: bool
    date_basis: str
    flags: list[str]
    dedup_key: str


class StatusOut(BaseModel):
    subscription_id: str
    kind: str
    outcome: str
    target_date: date | None
    date_basis: str
    flags: list[str]
    next_check_on: date | None


class SupersededOut(BaseModel):
    subscription_id: str
    kind: str
    target_date: date
    lead_days: int
    delivery_status: str
    reason: str


class MonitoringOut(BaseModel):
    status: str
    component_version: str | None
    errors: list[ErrorOut]
    candidates: list[CandidateOut]
    statuses: list[StatusOut]
    superseded: list[SupersededOut]


class AnalysisRunResponse(BaseModel):
    schema_version: str = SCHEMA_VERSION
    request_id: str
    status: str
    orchestrator_version: str
    as_of: date
    time_zone: str
    financial: FinancialOut
    monitoring: MonitoringOut
    notes: list[str]


def _errors(component: ComponentResult) -> list[ErrorOut]:
    return [ErrorOut(code=e.code.value, item_id=e.item_id) for e in component.errors]


def _financial(component: ComponentResult) -> FinancialOut:
    output = component.output if isinstance(component.output, FinancialOutput) else None
    items: list[FinancialItemOut] = []
    totals: list[CurrencyTotalOut] = []
    if output is not None:
        for item in output.items:
            r = item.result
            items.append(FinancialItemOut(
                subscription_id=item.subscription_id,
                status="INVALID" if r is None else r.status.value,
                original_amount=None if r is None else _money(r.original_amount),
                currency=None if r is None else r.currency,
                billing_cycle=None if r is None else r.billing_cycle.value,
                monthly_equivalent=None if r is None else _money(r.monthly_equivalent),
                monthly_equivalent_display=None if r is None else _display(r.monthly_equivalent),
                annual_equivalent=None if r is None else _money(r.annual_equivalent),
                annual_equivalent_display=None if r is None else _display(r.annual_equivalent),
                assumption=None if r is None else r.assumption,
                error_code=None if item.error is None else item.error.code.value,
            ))
        for total in output.totals.by_currency.values():
            t: CurrencyTotal = total
            totals.append(CurrencyTotalOut(
                currency=t.currency,
                monthly_total=_money(t.monthly_total) or "0",
                monthly_total_display=_display(t.monthly_total) or "0.00",
                annual_total=_money(t.annual_total) or "0",
                annual_total_display=_display(t.annual_total) or "0.00",
                subscription_count=t.subscription_count,
            ))
    return FinancialOut(
        status=component.status.value,
        component_version=component.component_version,
        errors=_errors(component),
        items=items,
        totals=totals,
        excluded_unknown=0 if output is None else output.totals.excluded_unknown,
        totals_complete=False if output is None else output.totals_complete,
    )


def _monitoring(component: ComponentResult) -> MonitoringOut:
    report = component.output if isinstance(component.output, MonitoringReport) else None
    if report is None:
        return MonitoringOut(status=component.status.value, component_version=component.component_version,
                             errors=_errors(component), candidates=[], statuses=[], superseded=[])
    return MonitoringOut(
        status=component.status.value,
        component_version=component.component_version,
        errors=_errors(component),
        candidates=[
            CandidateOut(
                subscription_id=c.subscription_id, kind=c.kind.value, target_date=c.target_date, lead_days=c.lead_days,
                fire_on=c.fire_on, notify_on=c.notify_on, days_until=c.days_until, is_catch_up=c.is_catch_up,
                date_basis=c.date_basis.value, flags=[f.value for f in c.flags], dedup_key=c.dedup_key,
            )
            for c in report.candidates
        ],
        statuses=[
            StatusOut(
                subscription_id=s.subscription_id, kind=s.kind.value, outcome=s.outcome.value, target_date=s.target_date,
                date_basis=s.date_basis.value, flags=[f.value for f in s.flags], next_check_on=s.next_check_on,
            )
            for s in report.statuses
        ],
        superseded=[
            SupersededOut(
                subscription_id=x.record.subscription_id, kind=x.record.kind.value, target_date=x.record.target_date,
                lead_days=x.record.lead_days, delivery_status=x.record.delivery_status.value, reason=x.reason.value,
            )
            for x in report.superseded
        ],
    )


def to_response(result: AnalysisResult) -> AnalysisRunResponse:
    return AnalysisRunResponse(
        request_id=result.request_id,
        status=result.status.value,
        orchestrator_version=result.orchestrator_version,
        as_of=result.as_of,
        time_zone=result.time_zone,
        financial=_financial(result.financial),
        monitoring=_monitoring(result.monitoring),
        notes=[n.value for n in result.notes],
    )


__all__ = ["AnalysisRunRequest", "AnalysisRunResponse", "ComponentStatus", "to_response"]
