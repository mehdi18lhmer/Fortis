"""Request models for the in-process analysis coordinator (Milestone 4).

The Python coordinator is **not** the system orchestrator. The Spring Boot backend
remains the authoritative orchestrator (ARCHITECTURE.md §3.3, §5): it owns events,
persistence, permissions, consent, retries, the outbox and notification delivery.
This module only describes one synchronous, side-effect-free analysis request for
**one user**, which the backend builds from records it has already authorized.

Validation done here (the "envelope") happens **before any component runs**:

- ``request_id`` and ``user_ref`` are IDs (1–128 characters from ``[A-Za-z0-9._:-]``).
- ``as_of`` is a strict calendar date (``date`` or ``"YYYY-MM-DD"``, never a datetime).
- ``time_zone`` is an exact IANA name from the pinned ``tzdata`` package
  (``fortis_ai.schemas.time_zones``); ``"Foo/Bar"`` and ``"AFRICA/CASABLANCA"`` are
  rejected. Zones are compared by exact name, and no date is ever converted.
- Every element has the expected type; iterables are frozen into tuples so a
  generator can't be consumed twice and the request can't change afterwards.
- V1 cross-component policy:
  - the Usage window's zone and the Monitoring preference zone must equal ``time_zone``;
  - the Usage window must end on or before ``as_of``.
  Usage and Monitoring are **not** required to share a date window.
- ``PriceInput.subscription_id`` values must be unique (checked in linear time).
- Collection sizes are bounded by the versioned limits ``REQUEST_LIMITS``
  (``REQUEST_LIMITS_VERSION = "request-limits-v1"``). A collection is measured
  **before** it is materialized or its elements are checked: ``len()`` when it has
  one, otherwise at most ``limit + 1`` items are read. The error names the
  collection and the limit, never its contents. These limits are a second line of
  defense: the Spring Boot backend (and the future FastAPI layer, with a body-size
  cap) must enforce them first.

Error messages of ``InvalidAnalysisRequestError`` are for developers and logs, and
they can contain input values (an ID, a date). They are **not public**: the backend
and the future FastAPI boundary must map them to stable public error codes.

Component inputs are not re-validated here. Typed inputs (``DailyUsageSummary``,
``SubscriptionSchedule`` …) validate themselves on construction, and price fields are
left raw so that the Financial Analyzer stays their only validator.

``subscription_id`` (Financial, Monitoring) and ``service_id`` (Usage) stay
independent: no mapping between them is assumed until a canonical one is approved.
"""

from __future__ import annotations

import itertools
from collections import Counter
from collections.abc import Callable, Iterable, Mapping, Sized
from dataclasses import dataclass
from datetime import date
from typing import TypeVar

from fortis_ai.schemas import usage as _usage_validation
from fortis_ai.schemas.readonly import ReadOnlyDict
from fortis_ai.schemas.monitoring import AlertPreferences, ReminderRecord, SubscriptionSchedule
from fortis_ai.schemas.usage import CoveragePolicy, DailyUsageSummary, ObservationWindow, SourceCoverage

__all__ = [
    "AnalysisRequest",
    "InvalidAnalysisRequestError",
    "MAX_COVERAGE",
    "MAX_EVIDENCE_REFS_PER_SCHEDULE",
    "MAX_HISTORY",
    "MAX_LEAD_DAYS_PER_KIND",
    "MAX_MONITORED_SERVICE_IDS",
    "MAX_PRICES",
    "MAX_SCHEDULES",
    "MAX_SERVICE_IDS",
    "MAX_USAGE_SUMMARIES",
    "MonitoringInput",
    "PriceInput",
    "REQUEST_LIMITS",
    "REQUEST_LIMITS_VERSION",
    "UsageInput",
]

#: Version of the request-size limits below. Change it whenever a limit changes.
REQUEST_LIMITS_VERSION = "request-limits-v1"
MAX_PRICES = 1_000
MAX_SCHEDULES = 1_000
MAX_HISTORY = 10_000
#: About 10 devices x 27 services x 366 days.
MAX_USAGE_SUMMARIES = 100_000
MAX_COVERAGE = 50
#: ``UsageInput.service_ids``.
MAX_SERVICE_IDS = 500
#: ``SourceCoverage.monitored_service_ids``, per coverage record.
MAX_MONITORED_SERVICE_IDS = 500
MAX_EVIDENCE_REFS_PER_SCHEDULE = 50
#: Per reminder kind (``renewal_lead_days`` and ``trial_lead_days`` separately).
MAX_LEAD_DAYS_PER_KIND = 10

#: Read-only view of every limit, by name.
REQUEST_LIMITS: Mapping[str, int] = ReadOnlyDict(
    {
        "prices": MAX_PRICES,
        "schedules": MAX_SCHEDULES,
        "history": MAX_HISTORY,
        "usage_summaries": MAX_USAGE_SUMMARIES,
        "coverage": MAX_COVERAGE,
        "service_ids": MAX_SERVICE_IDS,
        "monitored_service_ids": MAX_MONITORED_SERVICE_IDS,
        "evidence_refs_per_schedule": MAX_EVIDENCE_REFS_PER_SCHEDULE,
        "lead_days_per_kind": MAX_LEAD_DAYS_PER_KIND,
    }
)


class InvalidAnalysisRequestError(ValueError):
    """Raised when the request envelope is invalid. No component has run."""


_T = TypeVar("_T")


def _checked(fn: Callable[..., _T], *args: object) -> _T:
    try:
        return fn(*args)
    except _usage_validation.InvalidUsageError as error:
        raise InvalidAnalysisRequestError(str(error)) from error


def _id(name: str, value: object) -> str:
    return _checked(_usage_validation._require_id, name, value)


def _set(obj: object, field: str, value: object) -> None:
    object.__setattr__(obj, field, value)


def _too_many(name: str, limit: int) -> InvalidAnalysisRequestError:
    return InvalidAnalysisRequestError(f"{name} has more than {limit} items ({REQUEST_LIMITS_VERSION}).")


def _check_size(name: str, value: Sized, limit: int) -> None:
    if len(value) > limit:
        raise _too_many(name, limit)


def _typed_tuple(name: str, value: object, cls: type[_T], limit: int) -> tuple[_T, ...]:
    """Freeze ``value`` into a tuple, enforcing the size limit before reading it all."""
    if isinstance(value, (str, bytes)) or not isinstance(value, Iterable):
        raise InvalidAnalysisRequestError(f"{name} must be a collection of {cls.__name__}.")
    if isinstance(value, Sized):
        _check_size(name, value, limit)
    items = tuple(itertools.islice(value, limit + 1))
    if len(items) > limit:
        raise _too_many(name, limit)
    for item in items:
        if not isinstance(item, cls):
            raise InvalidAnalysisRequestError(f"{name} must contain only {cls.__name__}, got {type(item).__name__}.")
    return items


@dataclass(frozen=True)
class PriceInput:
    """One subscription's billed price for the Financial Analyzer.

    ``amount``, ``currency`` and ``billing_cycle`` are passed to ``monthly_equivalent``
    unchanged; invalid values become a per-item error in the result, not an exception.
    """

    subscription_id: str
    amount: object
    currency: object
    billing_cycle: object

    def __post_init__(self) -> None:
        _id("subscription_id", self.subscription_id)


@dataclass(frozen=True)
class UsageInput:
    """Arguments for ``analyze_usage``, frozen into tuples."""

    summaries: tuple[DailyUsageSummary, ...]
    coverage: tuple[SourceCoverage, ...]
    window: ObservationWindow
    policy: CoveragePolicy | None = None
    service_ids: tuple[str, ...] = ()

    def __post_init__(self) -> None:
        _set(self, "summaries", _typed_tuple("usage summaries", self.summaries, DailyUsageSummary, MAX_USAGE_SUMMARIES))
        _set(self, "coverage", _typed_tuple("usage coverage", self.coverage, SourceCoverage, MAX_COVERAGE))
        for record in self.coverage:
            _check_size("usage coverage monitored_service_ids", record.monitored_service_ids, MAX_MONITORED_SERVICE_IDS)
        if not isinstance(self.window, ObservationWindow):
            raise InvalidAnalysisRequestError("usage window must be an ObservationWindow.")
        if self.policy is not None and not isinstance(self.policy, CoveragePolicy):
            raise InvalidAnalysisRequestError("usage policy must be a CoveragePolicy or None.")
        _set(self, "service_ids", _typed_tuple("usage service_ids", self.service_ids, str, MAX_SERVICE_IDS))


@dataclass(frozen=True)
class MonitoringInput:
    """Arguments for ``evaluate_monitoring``, frozen into tuples.

    ``history`` must already be scoped to the authenticated user by the backend. It
    is passed to the Monitoring Engine exactly as given (same records, same order).
    """

    schedules: tuple[SubscriptionSchedule, ...]
    preferences: AlertPreferences
    history: tuple[ReminderRecord, ...] = ()

    def __post_init__(self) -> None:
        _set(
            self, "schedules", _typed_tuple("monitoring schedules", self.schedules, SubscriptionSchedule, MAX_SCHEDULES)
        )
        for schedule in self.schedules:
            _check_size("monitoring schedule evidence_refs", schedule.evidence_refs, MAX_EVIDENCE_REFS_PER_SCHEDULE)
        if not isinstance(self.preferences, AlertPreferences):
            raise InvalidAnalysisRequestError("monitoring preferences must be AlertPreferences.")
        _check_size("monitoring renewal_lead_days", self.preferences.renewal_lead_days, MAX_LEAD_DAYS_PER_KIND)
        _check_size("monitoring trial_lead_days", self.preferences.trial_lead_days, MAX_LEAD_DAYS_PER_KIND)
        _set(self, "history", _typed_tuple("monitoring history", self.history, ReminderRecord, MAX_HISTORY))


@dataclass(frozen=True)
class AnalysisRequest:
    """One synchronous analysis for one user. ``None`` means a component is not requested.

    Building a request performs **no authentication or authorization**: ``user_ref`` is
    an opaque value trusted as given. The backend must authenticate the caller and
    scope every input, including each Monitoring ``ReminderRecord``, to that user first.
    """

    request_id: str
    user_ref: str
    as_of: date
    time_zone: str
    prices: tuple[PriceInput, ...] | None = None
    usage: UsageInput | None = None
    monitoring: MonitoringInput | None = None

    def __post_init__(self) -> None:
        _id("request_id", self.request_id)
        _id("user_ref", self.user_ref)
        _set(self, "as_of", _checked(_usage_validation._parse_day, "as_of", self.as_of))
        _checked(_usage_validation._require_time_zone, "time_zone", self.time_zone)

        if self.prices is None and self.usage is None and self.monitoring is None:
            raise InvalidAnalysisRequestError("At least one component (prices, usage, monitoring) must be requested.")

        if self.prices is not None:
            prices = _typed_tuple("prices", self.prices, PriceInput, MAX_PRICES)
            counts = Counter(p.subscription_id for p in prices)
            duplicates = sorted(i for i, n in counts.items() if n > 1)
            if duplicates:
                raise InvalidAnalysisRequestError(f"prices contain duplicate subscription_id {duplicates[0]!r}.")
            _set(self, "prices", prices)

        if self.usage is not None:
            if not isinstance(self.usage, UsageInput):
                raise InvalidAnalysisRequestError("usage must be a UsageInput or None.")
            if self.usage.window.time_zone != self.time_zone:
                raise InvalidAnalysisRequestError(
                    "usage window time zone must equal the request time_zone (V1 policy)."
                )
            if self.usage.window.end > self.as_of:
                raise InvalidAnalysisRequestError("usage window must end on or before as_of (V1 policy).")

        if self.monitoring is not None:
            if not isinstance(self.monitoring, MonitoringInput):
                raise InvalidAnalysisRequestError("monitoring must be a MonitoringInput or None.")
            if self.monitoring.preferences.time_zone != self.time_zone:
                raise InvalidAnalysisRequestError(
                    "monitoring preference time zone must equal the request time_zone (V1 policy)."
                )
