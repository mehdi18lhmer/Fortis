"""Monitoring Engine inputs: subscription schedules, alert preferences, reminder history.

Rules (ARCHITECTURE.md §0 rule 5, §3, §6 subscription states, §8.3, §14; ADR 0003):

- A renewal or trial-end date is a **claim** from evidence, the user, or an estimate.
  It is never proof that a charge, renewal or cancellation happened. Dates whose
  basis is ``ESTIMATED`` are never described as confirmed or stated.
- An unknown date is ``None`` with basis ``UNKNOWN``. It never produces an alert.
- All dates are **local calendar dates**. The evaluation date (``as_of``) and the
  reminder dates are in ``AlertPreferences.time_zone``. Stated dates may come from
  a merchant in another zone; ``billing_date_time_zone`` records it when known.
  Nothing is converted between zones, and no date is shifted to compensate.
- Time zones follow the ``schemas.usage`` rules: a well-formed name that is an
  exact name in the pinned ``tzdata`` package. ``"Foo/Bar"`` and
  ``"AFRICA/CASABLANCA"`` are rejected. Zones are compared by exact name and no
  date is ever converted.
- Every value is validated when the object is created; objects are frozen.

Reminder history is a **structured** contract (``ReminderRecord``): the engine never
parses deduplication-key strings to recover past dates or leads.
"""

from __future__ import annotations

from collections.abc import Callable, Iterable
from dataclasses import dataclass
from datetime import date, timedelta
from enum import Enum
from typing import TypeVar

from fortis_ai.schemas import usage as _usage_validation
from fortis_ai.schemas.errors import StructuredErrorDetails

__all__ = [
    "AlertPreferences",
    "DateBasis",
    "DeliveryStatus",
    "InvalidMonitoringError",
    "MAX_LEAD_DAYS",
    "MIN_AS_OF",
    "ReminderKind",
    "ReminderRecord",
    "SubscriptionSchedule",
    "SubscriptionState",
]

#: Longest reminder lead time, in days (temporary default, ADR 0003).
MAX_LEAD_DAYS = 60
#: Earliest supported evaluation date, so that ``as_of - MAX_LEAD_DAYS`` exists.
MIN_AS_OF = date.min + timedelta(days=MAX_LEAD_DAYS)


class InvalidMonitoringError(StructuredErrorDetails, ValueError):
    """Raised for invalid or conflicting monitoring input.

    Engine-level errors carry a structured ``reason`` and ``record_refs`` when the
    culprit is known (``fortis_ai.schemas.errors``). The message is never public.
    """


class SubscriptionState(str, Enum):
    """Subscription states suggested in ARCHITECTURE.md §6."""

    UNKNOWN = "UNKNOWN"
    POSSIBLE = "POSSIBLE"
    LIKELY = "LIKELY"
    CONFIRMED_BILLING = "CONFIRMED_BILLING"
    TRIAL = "TRIAL"
    PAYMENT_FAILED = "PAYMENT_FAILED"
    PAUSED = "PAUSED"
    CANCELLATION_REQUESTED = "CANCELLATION_REQUESTED"
    CANCELLED_CONFIRMED = "CANCELLED_CONFIRMED"
    EXPIRED = "EXPIRED"


class DateBasis(str, Enum):
    """Where a renewal or trial-end date comes from. None of these proves a charge."""

    #: The date is written on validated evidence (receipt, invoice, provider response).
    STATED_ON_EVIDENCE = "STATED_ON_EVIDENCE"
    #: The user entered or corrected the date.
    USER_PROVIDED = "USER_PROVIDED"
    #: The date was estimated (e.g. from a billing cycle). Never described as confirmed.
    ESTIMATED = "ESTIMATED"
    #: No usable date.
    UNKNOWN = "UNKNOWN"


class ReminderKind(str, Enum):
    #: A renewal is expected on the target date (maps to ARCHITECTURE.md §10 ``RENEWAL_SOON``).
    RENEWAL_UPCOMING = "RENEWAL_UPCOMING"
    #: A trial ends on the target date (maps to §10 ``TRIAL_ENDING_SOON``). Not a charge claim.
    TRIAL_ENDING = "TRIAL_ENDING"


class DeliveryStatus(str, Enum):
    #: Accepted by the backend, not delivered yet; can still be cancelled.
    QUEUED = "QUEUED"
    #: Delivered to the user; **cannot be recalled**.
    DELIVERED = "DELIVERED"


# --- validation helpers (reuse the Milestone 2 format rules, with this module's error) -----

_T = TypeVar("_T")
_E = TypeVar("_E", bound=Enum)


def _checked(fn: Callable[..., _T], *args: object) -> _T:
    try:
        return fn(*args)
    except _usage_validation.InvalidUsageError as error:
        raise InvalidMonitoringError(str(error)) from error


def _id(name: str, value: object) -> str:
    return _checked(_usage_validation._require_id, name, value)


def _day(name: str, value: object) -> date:
    return _checked(_usage_validation._parse_day, name, value)


def _optional_day(name: str, value: object) -> date | None:
    return None if value is None else _day(name, value)


def _time_zone(name: str, value: object) -> str:
    return _checked(_usage_validation._require_time_zone, name, value)


def _enum(cls: type[_E], name: str, value: object) -> _E:
    return _checked(_usage_validation._parse_enum, cls, name, value)


def _id_tuple(name: str, value: object) -> tuple[str, ...]:
    if isinstance(value, (str, bytes)) or not isinstance(value, Iterable):
        raise InvalidMonitoringError(f"{name} must be a collection of IDs, not a string.")
    return tuple(sorted({_id(name, item) for item in value}))


def _lead_days(name: str, value: object) -> tuple[int, ...]:
    if isinstance(value, (str, bytes)) or not isinstance(value, Iterable):
        raise InvalidMonitoringError(f"{name} must be a collection of whole days.")
    leads = list(value)
    for lead in leads:
        if isinstance(lead, bool) or not isinstance(lead, int):
            raise InvalidMonitoringError(f"{name} must contain ints, got {type(lead).__name__}.")
        if not 0 <= lead <= MAX_LEAD_DAYS:
            raise InvalidMonitoringError(f"{name} values must be between 0 and {MAX_LEAD_DAYS}, got {lead}.")
    if len(set(leads)) != len(leads):
        raise InvalidMonitoringError(f"{name} must not contain duplicates.")
    return tuple(sorted(leads, reverse=True))  # longest lead first, e.g. (7, 3, 1)


def _set(obj: object, field: str, value: object) -> None:
    object.__setattr__(obj, field, value)


def _check_date_basis(label: str, value: date | None, basis: DateBasis, evidence: tuple[str, ...]) -> None:
    if value is None and basis is not DateBasis.UNKNOWN:
        raise InvalidMonitoringError(f"{label} is missing, so its basis must be UNKNOWN (got {basis.value}).")
    if value is not None and basis is DateBasis.UNKNOWN:
        raise InvalidMonitoringError(f"{label} has a date but basis UNKNOWN; give its real basis or no date.")
    if basis is DateBasis.STATED_ON_EVIDENCE and not evidence:
        raise InvalidMonitoringError(f"{label} is STATED_ON_EVIDENCE but no evidence_refs were given.")


# --- input types ------------------------------------------------------------------------


@dataclass(frozen=True)
class SubscriptionSchedule:
    """Backend-validated renewal facts for one subscription.

    ``next_renewal_on`` / ``trial_ends_on`` are local dates as stated (or estimated);
    each must be ``None`` exactly when its basis is ``UNKNOWN``. A
    ``STATED_ON_EVIDENCE`` basis requires at least one evidence reference.
    ``billing_date_time_zone`` is the zone those dates are expressed in, if known.
    """

    subscription_id: str
    state: SubscriptionState
    next_renewal_on: date | None = None
    renewal_date_basis: DateBasis = DateBasis.UNKNOWN
    trial_ends_on: date | None = None
    trial_date_basis: DateBasis = DateBasis.UNKNOWN
    billing_date_time_zone: str | None = None
    evidence_refs: tuple[str, ...] = ()

    def __post_init__(self) -> None:
        _id("subscription_id", self.subscription_id)
        _set(self, "state", _enum(SubscriptionState, "state", self.state))
        _set(self, "next_renewal_on", _optional_day("next_renewal_on", self.next_renewal_on))
        _set(self, "renewal_date_basis", _enum(DateBasis, "renewal_date_basis", self.renewal_date_basis))
        _set(self, "trial_ends_on", _optional_day("trial_ends_on", self.trial_ends_on))
        _set(self, "trial_date_basis", _enum(DateBasis, "trial_date_basis", self.trial_date_basis))
        if self.billing_date_time_zone is not None:
            _time_zone("billing_date_time_zone", self.billing_date_time_zone)
        _set(self, "evidence_refs", _id_tuple("evidence_refs", self.evidence_refs))
        _check_date_basis("next_renewal_on", self.next_renewal_on, self.renewal_date_basis, self.evidence_refs)
        _check_date_basis("trial_ends_on", self.trial_ends_on, self.trial_date_basis, self.evidence_refs)


@dataclass(frozen=True)
class AlertPreferences:
    """The user's explicit reminder settings. There are no built-in lead days.

    Lead days are whole days before the target date (0 = on the day), 0–60, no
    duplicates; they are stored longest first. An empty tuple means no reminders of
    that kind. ``allow_estimated_dates`` defaults to ``False``: estimated dates then
    produce a status, never an alert candidate.
    """

    preference_version: str
    time_zone: str
    renewal_lead_days: tuple[int, ...]
    trial_lead_days: tuple[int, ...]
    allow_estimated_dates: bool = False

    def __post_init__(self) -> None:
        _id("preference_version", self.preference_version)
        _time_zone("time_zone", self.time_zone)
        _set(self, "renewal_lead_days", _lead_days("renewal_lead_days", self.renewal_lead_days))
        _set(self, "trial_lead_days", _lead_days("trial_lead_days", self.trial_lead_days))
        if not isinstance(self.allow_estimated_dates, bool):
            raise InvalidMonitoringError("allow_estimated_dates must be True or False.")

    def lead_days_for(self, kind: ReminderKind) -> tuple[int, ...]:
        return self.renewal_lead_days if kind is ReminderKind.RENEWAL_UPCOMING else self.trial_lead_days


@dataclass(frozen=True)
class ReminderRecord:
    """A reminder the backend already queued or delivered, for one user.

    Identified by ``(subscription_id, kind, target_date, lead_days)``; deduplication
    keys are derived from these fields and never parsed back.

    There is deliberately no user field: the **backend must scope history to the
    authenticated user** and pass only that user's records, together with that user's
    ``user_ref``. Records from another user would be treated as this user's.
    """

    subscription_id: str
    kind: ReminderKind
    target_date: date
    lead_days: int
    delivery_status: DeliveryStatus

    def __post_init__(self) -> None:
        _id("subscription_id", self.subscription_id)
        _set(self, "kind", _enum(ReminderKind, "kind", self.kind))
        _set(self, "target_date", _day("target_date", self.target_date))
        lead = self.lead_days
        if isinstance(lead, bool) or not isinstance(lead, int) or not 0 <= lead <= MAX_LEAD_DAYS:
            raise InvalidMonitoringError(f"lead_days must be an int between 0 and {MAX_LEAD_DAYS}, got {lead!r}.")
        _set(self, "delivery_status", _enum(DeliveryStatus, "delivery_status", self.delivery_status))

    @property
    def identity(self) -> tuple[str, ReminderKind, date, int]:
        return (self.subscription_id, self.kind, self.target_date, self.lead_days)
