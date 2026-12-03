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
  Usage and Monitoring errors also carry the structured ``reason``, ``record_refs``
  and ``refs_truncated`` set at the original raise site (``fortis_ai.schemas.errors``):
  opaque event, subscription or device IDs only, at most 20, sorted. When no record
  can be reliably blamed, ``record_refs`` is empty; references are never invented.
- **Unexpected exceptions propagate** (``TypeError``, ``AssertionError``, any other).
  They indicate a bug, and are never turned into a result.
- Financial runs per price item: invalid items are reported individually, and totals
  cover only the computed items. ``FinancialOutput.totals_complete`` says whether the
  totals are confirmed complete (see ``FinancialOutput``).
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
``NOT_REQUESTED`` components don't affect the overall status. A run in which **no**
component was requested is impossible: ``AnalysisRequest`` rejects it, and if a
request object bypassed that check (e.g. built with ``object.__new__`` or changed
afterwards), ``run_analysis`` raises ``InvalidAnalysisRequestError`` instead of
reporting ``COMPLETED``.

``COMPLETED`` means no requested component reported an error. It does **not** mean
the Financial totals are complete: check ``FinancialOutput.totals_complete``.

Immutability and hashing
------------------------
Results are frozen dataclasses whose fields are immutable (tuples, enums, ``Decimal``,
``date``, ``str``, read-only dicts). They are comparable (``==``) but **not
guaranteed hashable**: ``CurrencyTotals.by_currency`` is a read-only ``dict``, which
Python can't hash. ``dataclasses.asdict``, ``copy.deepcopy`` and ``pickle`` work; for
JSON, ``Decimal`` and ``date`` values need an explicit encoding (e.g. strings). The
shared Java–Python wire format is not defined yet.
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass
from datetime import date
from enum import Enum

from fortis_ai.analyzers import financial as _financial
from fortis_ai.analyzers import monitoring as _monitoring
from fortis_ai.analyzers import usage as _usage
from fortis_ai.analyzers.financial import CurrencyTotals, EquivalentStatus, MonthlyEquivalent
from fortis_ai.analyzers.monitoring import MonitoringReport
from fortis_ai.analyzers.usage import UsageReport
from fortis_ai.schemas.errors import ErrorReason, RecordRef, StructuredErrorDetails
from fortis_ai.schemas.money import InvalidMoneyError
from fortis_ai.schemas.monitoring import InvalidMonitoringError
from fortis_ai.schemas.orchestration import AnalysisRequest, InvalidAnalysisRequestError
from fortis_ai.schemas.readonly import ReadOnlyDict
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
    "NoteDetail",
    "ORCHESTRATOR_VERSION",
    "PriceState",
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
#: Read-only, so no caller can change them for the whole process.
ERROR_DESCRIPTIONS: Mapping[ErrorCode, str] = ReadOnlyDict({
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
})


class AnalysisNote(str, Enum):
    """Cross-component observations. They are informational, not errors."""

    #: Financial totals cover only successful price items; failed items are excluded.
    FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS = "FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS"
    #: Some valid prices have an unknown amount or billing cycle. They are left out of
    #: the totals and **not counted as zero**.
    FINANCIAL_TOTALS_EXCLUDE_UNKNOWN_PRICES = "FINANCIAL_TOTALS_EXCLUDE_UNKNOWN_PRICES"
    #: Financial was requested with an empty price list. The empty totals mean "nothing
    #: was supplied", **not** that the user spends nothing.
    FINANCIAL_NO_PRICES_SUPPLIED = "FINANCIAL_NO_PRICES_SUPPLIED"
    #: A subscription has a Monitoring schedule but no price input at all.
    SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE = "SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE"
    #: A subscription has a Monitoring schedule and a price input that could not be
    #: used in the totals (invalid, or unknown amount or cycle).
    SUBSCRIPTION_SCHEDULED_WITH_UNUSABLE_PRICE = "SUBSCRIPTION_SCHEDULED_WITH_UNUSABLE_PRICE"
    #: A subscription has a price input but no Monitoring schedule.
    SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE = "SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE"


class PriceState(str, Enum):
    """How one subscription's price contributes to the Financial totals."""

    #: No ``PriceInput`` was supplied for the subscription.
    NO_PRICE_INPUT = "NO_PRICE_INPUT"
    #: A ``PriceInput`` was supplied but is not in the totals: it is invalid, or its
    #: amount or billing cycle is unknown (unknown is never treated as zero).
    UNUSABLE_PRICE = "UNUSABLE_PRICE"
    #: The monthly and annual equivalents were computed and are in the totals.
    COMPUTED = "COMPUTED"


@dataclass(frozen=True)
class ComponentError:
    """A known domain error, described safely.

    - ``item_id``: the subscription_id for Financial item errors (a caller-supplied
      ID), otherwise ``None``.
    - ``reason``, ``record_refs``, ``refs_truncated``: structured details from the
      original raise site (Usage and Monitoring). Empty when no record can be
      reliably blamed.
    """

    code: ErrorCode
    description: str
    item_id: str | None = None
    reason: ErrorReason | None = None
    record_refs: tuple[RecordRef, ...] = ()
    refs_truncated: bool = False


@dataclass(frozen=True)
class FinancialItemResult:
    subscription_id: str
    result: MonthlyEquivalent | None
    error: ComponentError | None

    @property
    def price_state(self) -> PriceState:
        """``COMPUTED`` or ``UNUSABLE_PRICE`` (an item always has a price input)."""
        if self.result is not None and self.result.status is EquivalentStatus.COMPUTED:
            return PriceState.COMPUTED
        return PriceState.UNUSABLE_PRICE


@dataclass(frozen=True)
class FinancialOutput:
    """Per-item results (sorted by subscription_id) and per-currency totals.

    ``totals`` covers only computed items. Every supplied item is counted exactly once:
    ``computed_items + unknown_items + failed_items == len(items)``.

    - ``failed_items``: invalid prices (zero, negative, malformed …), each with an error.
      ``totals_exclude_failed_items`` is ``True`` exactly when ``failed_items > 0``.
    - ``unknown_items``: valid prices whose amount or billing cycle is unknown. They are
      left out of the totals and **never counted as zero** (equals
      ``totals.excluded_unknown``).
    - ``computed_items``: items included in the totals.
    - ``totals_complete``: ``True`` only when at least one price was supplied and every
      supplied price was computed. Only then are the totals confirmed totals of the
      supplied prices. With an empty price list it is ``False``: empty totals mean
      nothing was supplied, not that the user spends nothing.

    Totals are never combined across currencies.
    """

    items: tuple[FinancialItemResult, ...]
    totals: CurrencyTotals
    failed_items: int
    totals_exclude_failed_items: bool
    computed_items: int
    unknown_items: int
    totals_complete: bool


@dataclass(frozen=True)
class ComponentResult:
    component: ComponentName
    status: ComponentStatus
    #: The component's own version (e.g. "usage-v1"); None when not requested.
    component_version: str | None
    output: FinancialOutput | UsageReport | MonitoringReport | None
    errors: tuple[ComponentError, ...]


@dataclass(frozen=True)
class NoteDetail:
    """The subscriptions a note is about, sorted by ID. Empty for notes about the whole
    run (``FINANCIAL_NO_PRICES_SUPPLIED``)."""

    note: AnalysisNote
    subscription_ids: tuple[str, ...]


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
    #: One entry per note, in the same order as ``notes``.
    note_details: tuple[NoteDetail, ...]


_NOTE_ORDER = {member: index for index, member in enumerate(AnalysisNote)}


def _error(code: ErrorCode, item_id: str | None = None) -> ComponentError:
    return ComponentError(code=code, description=ERROR_DESCRIPTIONS[code], item_id=item_id)


def _domain_error(code: ErrorCode, error: StructuredErrorDetails) -> ComponentError:
    """Copy only the structured details; the exception message is never used."""
    return ComponentError(
        code=code,
        description=ERROR_DESCRIPTIONS[code],
        reason=error.reason,
        record_refs=error.record_refs,
        refs_truncated=error.refs_truncated,
    )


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
    computed = sum(1 for item in items if item.price_state is PriceState.COMPUTED)
    unknown = len(succeeded) - computed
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
        computed_items=computed,
        unknown_items=unknown,
        totals_complete=bool(items) and computed == len(items),
    )
    return ComponentResult(ComponentName.FINANCIAL, status, _financial.ANALYZER_VERSION, output, tuple(failed))


def _run_usage(request: AnalysisRequest) -> ComponentResult:
    if request.usage is None:
        return _not_requested(ComponentName.USAGE)
    u = request.usage
    try:
        report = _usage.analyze_usage(u.summaries, u.coverage, u.window, u.policy, u.service_ids)
    except ConflictingEventError as raised:
        error = _domain_error(ErrorCode.CONFLICTING_USAGE_EVENTS, raised)
    except InvalidUsageError as raised:
        error = _domain_error(ErrorCode.INVALID_USAGE_INPUT, raised)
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
    except InvalidMonitoringError as raised:
        error = _domain_error(ErrorCode.INVALID_MONITORING_INPUT, raised)
        return ComponentResult(
            ComponentName.MONITORING, ComponentStatus.FAILED, _monitoring.ENGINE_VERSION, None, (error,)
        )
    return ComponentResult(
        ComponentName.MONITORING, ComponentStatus.SUCCEEDED, _monitoring.ENGINE_VERSION, report, ()
    )


# --- combination ----------------------------------------------------------------------------


def _overall(results: list[ComponentResult]) -> RunStatus:
    requested = [r.status for r in results if r.status is not ComponentStatus.NOT_REQUESTED]
    if not requested:
        # Never report COMPLETED for a run that did nothing (all([]) would be True).
        raise InvalidAnalysisRequestError("At least one component (prices, usage, monitoring) must be requested.")
    if all(s is ComponentStatus.SUCCEEDED for s in requested):
        return RunStatus.COMPLETED
    if all(s is ComponentStatus.FAILED for s in requested):
        return RunStatus.FAILED
    return RunStatus.PARTIAL


def _notes(request: AnalysisRequest, financial: ComponentResult) -> tuple[NoteDetail, ...]:
    """Notes come from Financial item **outcomes**, not from which IDs were supplied."""
    found: dict[AnalysisNote, list[str]] = {}
    output = financial.output
    if isinstance(output, FinancialOutput):
        if output.totals_exclude_failed_items:
            found[AnalysisNote.FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS] = [
                item.subscription_id for item in output.items if item.error is not None
            ]
        if output.unknown_items:
            found[AnalysisNote.FINANCIAL_TOTALS_EXCLUDE_UNKNOWN_PRICES] = [
                item.subscription_id
                for item in output.items
                if item.error is None and item.price_state is PriceState.UNUSABLE_PRICE
            ]
        if not output.items:
            found[AnalysisNote.FINANCIAL_NO_PRICES_SUPPLIED] = []
        if request.monitoring is not None:
            states = {item.subscription_id: item.price_state for item in output.items}
            scheduled = {s.subscription_id for s in request.monitoring.schedules}
            by_state: dict[AnalysisNote, list[str]] = {
                AnalysisNote.SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE: [
                    i for i in scheduled if states.get(i, PriceState.NO_PRICE_INPUT) is PriceState.NO_PRICE_INPUT
                ],
                AnalysisNote.SUBSCRIPTION_SCHEDULED_WITH_UNUSABLE_PRICE: [
                    i for i in scheduled if states.get(i) is PriceState.UNUSABLE_PRICE
                ],
                AnalysisNote.SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE: [i for i in states if i not in scheduled],
            }
            found.update({note: ids for note, ids in by_state.items() if ids})
    return tuple(
        NoteDetail(note, tuple(sorted(found[note]))) for note in sorted(found, key=_NOTE_ORDER.__getitem__)
    )


def run_analysis(request: AnalysisRequest) -> AnalysisResult:
    """Run the requested components for one user and combine their results.

    Args:
        request: a validated ``AnalysisRequest`` (validation happens on construction).

    Returns:
        An ``AnalysisResult``. Known domain errors are reported per component with
        stable codes and safe descriptions; independent components still run.

    Raises:
        TypeError: ``request`` is not an ``AnalysisRequest``.
        InvalidAnalysisRequestError: no component is requested (only possible when the
            request bypassed its own validation).
        Any unexpected exception raised by a component (a bug) is propagated unchanged.
    """
    if not isinstance(request, AnalysisRequest):
        raise TypeError("request must be an AnalysisRequest.")
    financial = _run_financial(request)
    usage = _run_usage(request)
    monitoring = _run_monitoring(request)
    status = _overall([financial, usage, monitoring])
    details = _notes(request, financial)
    return AnalysisResult(
        orchestrator_version=ORCHESTRATOR_VERSION,
        request_id=request.request_id,
        user_ref=request.user_ref,
        as_of=request.as_of,
        time_zone=request.time_zone,
        status=status,
        financial=financial,
        usage=usage,
        monitoring=monitoring,
        notes=tuple(detail.note for detail in details),
        note_details=details,
    )
