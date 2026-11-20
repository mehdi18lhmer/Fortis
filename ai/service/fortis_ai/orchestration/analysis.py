"""In-process analysis coordinator — Milestone 4 ("Orchestrator V1").

**Not the system orchestrator.** The Spring Boot backend remains the authoritative
orchestrator (ARCHITECTURE.md §3.3, §5): events, persistence, authorization,
consent, retries, the outbox and notification delivery all stay there. This module
runs the three deterministic components for **one user** in one synchronous call
and returns a single result. It never persists, sends, schedules or delivers
anything, never reads the clock, and calls no LLM or network service.

Security boundary
-----------------
This coordinator performs **no authentication, authorization, consent or ownership
checks**, and it never claims to. ``user_ref`` is an opaque value trusted as given,
not a verified identity. The backend must authenticate the caller, check consent and
ownership, and scope **every** input to that user, including each ``ReminderRecord``
in the Monitoring history (records carry no user field), before calling
``run_analysis``. ``user_ref`` and ``history`` are passed to the Monitoring Engine
unchanged.

Execution
---------
1. The request envelope was already validated when ``AnalysisRequest`` was created.
2. Requested components run in a fixed order — Financial, Usage, Monitoring — each
   through its existing public function. They are independent in V1: a component's
   known domain error never stops the others.
3. Results are combined into an ``AnalysisResult`` with an overall status.

Errors
------
- **Known domain errors** (the components' own validation errors) become a
  ``ComponentError`` with a stable ``code`` and a fixed, safe ``description``. The
  raw exception message is **not** returned, because it can contain input values.
- **Unexpected exceptions propagate** (``TypeError``, ``AssertionError``, any other).
  They indicate a bug, and are never turned into a result.
- Financial runs per price item: invalid items are reported individually, and totals
  cover only the successful items (``FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS``).
- Usage and Monitoring are all-or-nothing, as designed: no record is ever dropped to
  make the rest succeed.

There are no retries: every component is pure and deterministic, so a retry would
return the same result or the same error.

Status
------
- ``COMPLETED``: every requested component succeeded.
- ``PARTIAL``: some requested work succeeded and some failed (including a
  partially successful Financial analysis).
- ``FAILED``: no requested work succeeded.
``NOT_REQUESTED`` components don't affect the overall status.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date
from enum import Enum

from fortis_ai.analyzers import financial as _financial
from fortis_ai.analyzers import monitoring as _monitoring
from fortis_ai.analyzers import usage as _usage
from fortis_ai.analyzers.financial import CurrencyTotals, MonthlyEquivalent
from fortis_ai.analyzers.monitoring import MonitoringReport
from fortis_ai.analyzers.usage import UsageReport
from fortis_ai.schemas.money import InvalidMoneyError
from fortis_ai.schemas.monitoring import InvalidMonitoringError
from fortis_ai.schemas.orchestration import AnalysisRequest
from fortis_ai.schemas.usage import ConflictingEventError, InvalidUsageError

__all__ = [
    "AnalysisNote",
    "AnalysisResult",
    "ComponentError",
    "ComponentName",
    "ComponentResult",
    "ComponentStatus",
    "ERROR_DESCRIPTIONS",
    "ErrorCode",
    "FinancialItemResult",
    "FinancialOutput",
    "ORCHESTRATOR_VERSION",
    "RunStatus",
    "run_analysis",
]

#: Version of the coordination logic (component versions are reported separately).
ORCHESTRATOR_VERSION = "orchestrator-v1"


class ComponentName(str, Enum):
    FINANCIAL = "FINANCIAL"
    USAGE = "USAGE"
    MONITORING = "MONITORING"


class ComponentStatus(str, Enum):
    SUCCEEDED = "SUCCEEDED"
    #: Some items succeeded and some failed (Financial only).
    PARTIAL = "PARTIAL"
    FAILED = "FAILED"
    NOT_REQUESTED = "NOT_REQUESTED"


class RunStatus(str, Enum):
    COMPLETED = "COMPLETED"
    PARTIAL = "PARTIAL"
    FAILED = "FAILED"


class ErrorCode(str, Enum):
    """Stable error codes. Each has a fixed, safe description (``ERROR_DESCRIPTIONS``)."""

    INVALID_PRICE_INPUT = "INVALID_PRICE_INPUT"
    INVALID_USAGE_INPUT = "INVALID_USAGE_INPUT"
    CONFLICTING_USAGE_EVENTS = "CONFLICTING_USAGE_EVENTS"
    INVALID_MONITORING_INPUT = "INVALID_MONITORING_INPUT"


#: Safe, fixed descriptions: they never contain input values or raw exception text.
ERROR_DESCRIPTIONS: dict[ErrorCode, str] = {
    ErrorCode.INVALID_PRICE_INPUT: (
        "The price could not be analyzed: the amount, currency or billing cycle is invalid or out of range."
    ),
    ErrorCode.INVALID_USAGE_INPUT: (
        "Usage could not be analyzed: some usage records are invalid or inconsistent with their coverage metadata."
    ),
    ErrorCode.CONFLICTING_USAGE_EVENTS: (
        "Usage could not be analyzed: duplicate usage events disagree, so none of them was chosen."
    ),
    ErrorCode.INVALID_MONITORING_INPUT: (
        "Reminders could not be planned: the schedules, reminder history or evaluation date are invalid or conflicting."
    ),
}


class AnalysisNote(str, Enum):
    """Cross-component observations. They are informational, not errors."""

    #: Financial totals cover only successful price items; failed items are excluded.
    FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS = "FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS"
    #: A subscription has a Monitoring schedule but no price input.
    SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE = "SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE"
    #: A subscription has a price input but no Monitoring schedule.
    SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE = "SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE"


@dataclass(frozen=True)
class ComponentError:
    """A known domain error, described safely. ``item_id`` is the subscription_id for
    Financial item errors (a caller-supplied ID), otherwise ``None``."""

    code: ErrorCode
    description: str
    item_id: str | None = None


@dataclass(frozen=True)
class FinancialItemResult:
    subscription_id: str
    result: MonthlyEquivalent | None
    error: ComponentError | None


@dataclass(frozen=True)
class FinancialOutput:
    """Per-item results (sorted by subscription_id) and per-currency totals.

    ``totals`` covers only items with a result. Whether failed prices were excluded is
    given by structured fields, never only by a note: ``totals_exclude_failed_items``
    (``True`` exactly when ``failed_items > 0``) and the component status ``PARTIAL``.
    This is separate from ``totals.excluded_unknown``, which counts *valid* prices with
    an unknown amount or cycle (the Financial Analyzer's own rule). Totals are never
    combined across currencies.
    """

    items: tuple[FinancialItemResult, ...]
    totals: CurrencyTotals
    failed_items: int
    totals_exclude_failed_items: bool


@dataclass(frozen=True)
class ComponentResult:
    component: ComponentName
    status: ComponentStatus
    #: The component's own version (e.g. "usage-v1"); None when not requested.
    component_version: str | None
    output: FinancialOutput | UsageReport | MonitoringReport | None
    errors: tuple[ComponentError, ...]


@dataclass(frozen=True)
class AnalysisResult:
    orchestrator_version: str
    request_id: str
    user_ref: str
    as_of: date
    time_zone: str
    status: RunStatus
    financial: ComponentResult
    usage: ComponentResult
    monitoring: ComponentResult
    notes: tuple[AnalysisNote, ...]


_NOTE_ORDER = {member: index for index, member in enumerate(AnalysisNote)}


def _error(code: ErrorCode, item_id: str | None = None) -> ComponentError:
    return ComponentError(code=code, description=ERROR_DESCRIPTIONS[code], item_id=item_id)


def _not_requested(component: ComponentName) -> ComponentResult:
    return ComponentResult(component, ComponentStatus.NOT_REQUESTED, None, None, ())


# --- components -----------------------------------------------------------------------------


def _run_financial(request: AnalysisRequest) -> ComponentResult:
    if request.prices is None:
        return _not_requested(ComponentName.FINANCIAL)
    items: list[FinancialItemResult] = []
    for price in sorted(request.prices, key=lambda p: p.subscription_id):
        try:
            result = _financial.monthly_equivalent(price.amount, price.currency, price.billing_cycle)
        except InvalidMoneyError:
            error = _error(ErrorCode.INVALID_PRICE_INPUT, price.subscription_id)
            items.append(FinancialItemResult(price.subscription_id, None, error))
        else:
            items.append(FinancialItemResult(price.subscription_id, result, None))

    succeeded = [item.result for item in items if item.result is not None]
    failed = [item.error for item in items if item.error is not None]
    totals = _financial.totals_by_currency(succeeded)
    if failed and not succeeded:
        status = ComponentStatus.FAILED
    elif failed:
        status = ComponentStatus.PARTIAL
    else:
        status = ComponentStatus.SUCCEEDED
    output = FinancialOutput(
        items=tuple(items),
        totals=totals,
        failed_items=len(failed),
        totals_exclude_failed_items=bool(failed),
    )
    return ComponentResult(ComponentName.FINANCIAL, status, _financial.ANALYZER_VERSION, output, tuple(failed))


def _run_usage(request: AnalysisRequest) -> ComponentResult:
    if request.usage is None:
        return _not_requested(ComponentName.USAGE)
    u = request.usage
    try:
        report = _usage.analyze_usage(u.summaries, u.coverage, u.window, u.policy, u.service_ids)
    except ConflictingEventError:
        error = _error(ErrorCode.CONFLICTING_USAGE_EVENTS)
    except InvalidUsageError:
        error = _error(ErrorCode.INVALID_USAGE_INPUT)
    else:
        return ComponentResult(ComponentName.USAGE, ComponentStatus.SUCCEEDED, _usage.ANALYZER_VERSION, report, ())
    return ComponentResult(ComponentName.USAGE, ComponentStatus.FAILED, _usage.ANALYZER_VERSION, None, (error,))


def _run_monitoring(request: AnalysisRequest) -> ComponentResult:
    if request.monitoring is None:
        return _not_requested(ComponentName.MONITORING)
    m = request.monitoring
    try:
        # user_ref, as_of and history are passed exactly as given: no records added,
        # removed, reordered or derived here.
        report = _monitoring.evaluate_monitoring(m.schedules, m.preferences, request.as_of, request.user_ref, m.history)
    except InvalidMonitoringError:
        error = _error(ErrorCode.INVALID_MONITORING_INPUT)
        return ComponentResult(
            ComponentName.MONITORING, ComponentStatus.FAILED, _monitoring.ENGINE_VERSION, None, (error,)
        )
    return ComponentResult(
        ComponentName.MONITORING, ComponentStatus.SUCCEEDED, _monitoring.ENGINE_VERSION, report, ()
    )


# --- combination ----------------------------------------------------------------------------


def _overall(results: list[ComponentResult]) -> RunStatus:
    requested = [r.status for r in results if r.status is not ComponentStatus.NOT_REQUESTED]
    if all(s is ComponentStatus.SUCCEEDED for s in requested):
        return RunStatus.COMPLETED
    if all(s is ComponentStatus.FAILED for s in requested):
        return RunStatus.FAILED
    return RunStatus.PARTIAL


def _notes(request: AnalysisRequest, financial: ComponentResult) -> tuple[AnalysisNote, ...]:
    found: set[AnalysisNote] = set()
    if isinstance(financial.output, FinancialOutput) and financial.output.totals_exclude_failed_items:
        found.add(AnalysisNote.FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS)
    if request.prices is not None and request.monitoring is not None:
        priced = {p.subscription_id for p in request.prices}
        scheduled = {s.subscription_id for s in request.monitoring.schedules}
        if scheduled - priced:
            found.add(AnalysisNote.SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE)
        if priced - scheduled:
            found.add(AnalysisNote.SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE)
    return tuple(sorted(found, key=_NOTE_ORDER.__getitem__))


def run_analysis(request: AnalysisRequest) -> AnalysisResult:
    """Run the requested components for one user and combine their results.

    Args:
        request: a validated ``AnalysisRequest`` (validation happens on construction).

    Returns:
        An ``AnalysisResult``. Known domain errors are reported per component with
        stable codes and safe descriptions; independent components still run.

    Raises:
        TypeError: ``request`` is not an ``AnalysisRequest``.
        Any unexpected exception raised by a component (a bug) is propagated unchanged.
    """
    if not isinstance(request, AnalysisRequest):
        raise TypeError("request must be an AnalysisRequest.")
    financial = _run_financial(request)
    usage = _run_usage(request)
    monitoring = _run_monitoring(request)
    return AnalysisResult(
        orchestrator_version=ORCHESTRATOR_VERSION,
        request_id=request.request_id,
        user_ref=request.user_ref,
        as_of=request.as_of,
        time_zone=request.time_zone,
        status=_overall([financial, usage, monitoring]),
        financial=financial,
        usage=usage,
        monitoring=monitoring,
        notes=_notes(request, financial),
    )
