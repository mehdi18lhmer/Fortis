"""Request models for the in-process analysis coordinator (Milestone 4).

The Python coordinator is **not** the system orchestrator. The Spring Boot backend
remains the authoritative orchestrator (ARCHITECTURE.md §3.3, §5): it owns events,
persistence, permissions, consent, retries, the outbox and notification delivery.
This module only describes one synchronous, side-effect-free analysis request for
**one user**, which the backend builds from records it has already authorized.

Validation done here (the "envelope") happens **before any component runs**:

- ``request_id`` and ``user_ref`` are IDs (1–128 characters from ``[A-Za-z0-9._:-]``).
- ``as_of`` is a strict calendar date (``date`` or ``"YYYY-MM-DD"``, never a datetime).
- ``time_zone`` is well-formed. **Validation is format-only**: names are not checked
  against the IANA database, and zones are compared by exact name.
- Every element has the expected type; iterables are frozen into tuples so a
  generator can't be consumed twice and the request can't change afterwards.
- V1 cross-component policy:
  - the Usage window's zone and the Monitoring preference zone must equal ``time_zone``;
  - the Usage window must end on or before ``as_of``.
  Usage and Monitoring are **not** required to share a date window.
- ``PriceInput.subscription_id`` values must be unique.

Component inputs are not re-validated here. Typed inputs (``DailyUsageSummary``,
``SubscriptionSchedule`` …) validate themselves on construction, and price fields are
left raw so that the Financial Analyzer stays their only validator.

``subscription_id`` (Financial, Monitoring) and ``service_id`` (Usage) stay
independent: no mapping between them is assumed until a canonical one is approved.
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from dataclasses import dataclass
from datetime import date
from typing import TypeVar

from fortis_ai.schemas import usage as _usage_validation
from fortis_ai.schemas.monitoring import AlertPreferences, ReminderRecord, SubscriptionSchedule
from fortis_ai.schemas.usage import CoveragePolicy, DailyUsageSummary, ObservationWindow, SourceCoverage

__all__ = [
    "AnalysisRequest",
    "InvalidAnalysisRequestError",
    "MonitoringInput",
    "PriceInput",
    "UsageInput",
]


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


def _typed_tuple(name: str, value: object, cls: type[_T]) -> tuple[_T, ...]:
    if isinstance(value, (str, bytes)) or not isinstance(value, Iterable):
        raise InvalidAnalysisRequestError(f"{name} must be a collection of {cls.__name__}.")
    items = tuple(value)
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
        _set(self, "summaries", _typed_tuple("usage summaries", self.summaries, DailyUsageSummary))
        _set(self, "coverage", _typed_tuple("usage coverage", self.coverage, SourceCoverage))
        if not isinstance(self.window, ObservationWindow):
            raise InvalidAnalysisRequestError("usage window must be an ObservationWindow.")
        if self.policy is not None and not isinstance(self.policy, CoveragePolicy):
            raise InvalidAnalysisRequestError("usage policy must be a CoveragePolicy or None.")
        _set(self, "service_ids", _typed_tuple("usage service_ids", self.service_ids, str))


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
        _set(self, "schedules", _typed_tuple("monitoring schedules", self.schedules, SubscriptionSchedule))
        if not isinstance(self.preferences, AlertPreferences):
            raise InvalidAnalysisRequestError("monitoring preferences must be AlertPreferences.")
        _set(self, "history", _typed_tuple("monitoring history", self.history, ReminderRecord))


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
            prices = _typed_tuple("prices", self.prices, PriceInput)
            ids = [p.subscription_id for p in prices]
            duplicates = sorted({i for i in ids if ids.count(i) > 1})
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
