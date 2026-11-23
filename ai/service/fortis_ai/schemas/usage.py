"""Usage input types: daily usage summaries, source coverage metadata, windows, policy.

Rules (ARCHITECTURE.md §4, §6.1 ``usage_daily``, §7.2, §8.2, §19 rule 6; ADR 0003):

- A missing observation is **unknown**, never zero. A verified zero needs an explicit
  row with ``observed_seconds == 0`` and ``day_coverage == FULL_DAY``.
- Observed usage says the service was active on a monitored device; it is not
  evidence of payment, of a paid plan, or of usage on other devices.
- Every value is validated when the object is created, so an invalid instance
  cannot exist. Objects are frozen.

Time-zone contract
------------------
- ``DailyUsageSummary.day`` is a **local calendar date in the device's time zone**,
  which is declared explicitly as an IANA name (e.g. ``"Africa/Casablanca"``) on both
  the summary and the device's ``SourceCoverage``. They must match.
- ``ObservationWindow`` declares the time zone its dates are expressed in.
- Time zones are compared **by exact name**; no conversion is done. Different names
  are never treated as equivalent, even if their UTC offsets coincide on some dates
  (aliases such as ``"UTC"`` vs ``"Etc/UTC"`` count as different). Days from
  devices in another zone are not aligned with window days; the analyzer reports
  them per device and flags the mismatch.
- A device changing time zone is not supported in this version: a summary whose
  zone differs from its device's declared zone is rejected.
- A name is valid when it has the expected *format* (``"UTC"`` or
  ``Area/Location[/Sub]`` with ASCII letters, digits, ``_``, ``+`` and ``-``) **and**
  it is an exact name in the pinned ``tzdata`` package (``fortis_ai.schemas.time_zones``),
  never the host's database. Nonexistent names (``"Foo/Bar"``) and wrongly
  capitalized ones (``"AFRICA/CASABLANCA"``) are rejected; abbreviations and
  offsets (``"GMT"``, ``"CET"``, ``"+01:00"``) are rejected by the format rule even
  though some exist in the database. Links such as ``"US/Pacific"`` and
  ``"Etc/GMT+1"`` (which means UTC−1) are accepted as written. Validation never
  converts a date.

Identifier assumptions (must hold before data reaches this package)
--------------------------------------------------------------------
- **``service_id`` has one meaning across all devices and sources.** The analyzer
  groups rows by exact string; it does not map app package names or aliases to a
  service (e.g. an Android package ID and a desktop app name). The backend must
  canonicalize them first (ARCHITECTURE.md §6.1 ``merchants.known_app_package_ids``).
  IDs are case-sensitive: ``"Canva"`` and ``"canva"`` are different services.
- **``event_id`` is unique across all devices and sources** in one analysis call
  (e.g. namespaced by the backend). The same event ID with different content is
  always treated as a conflict, even across devices.
- ``(source, device_id)`` identifies a device. The same ``device_id`` under two
  sources is treated as two devices.

Authorization
-------------
``SourceCoverage`` is **observational metadata** describing what a source reports it
monitored. It is **not proof of consent**, device ownership, or authentication.
Those are enforced by the backend before data reaches this package (§19 rules 1, 3).
The analyzer only checks that rows are *consistent* with the declared metadata.

Sources are hypothetical labels for this milestone; no collector exists yet.
"""

from __future__ import annotations

import re
from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from enum import Enum
from fractions import Fraction
from typing import TypeVar

from fortis_ai.schemas.errors import StructuredErrorDetails
from fortis_ai.schemas.time_zones import available_time_zones

__all__ = [
    "ConflictingEventError",
    "CoveragePolicy",
    "CoverageState",
    "DailyUsageSummary",
    "DayCoverage",
    "InvalidUsageError",
    "MAX_OBSERVED_SECONDS_PER_DAY",
    "MAX_WINDOW_DAYS",
    "ObservationWindow",
    "SourceCoverage",
    "UsageSource",
]

#: Per-row cap. A local day can be 23 or 25 hours on DST changes; the cap is 24 h (ADR 0003).
MAX_OBSERVED_SECONDS_PER_DAY = 86_400
#: Longest supported observation window, inclusive.
MAX_WINDOW_DAYS = 366

_ID_PATTERN = re.compile(r"[A-Za-z0-9._:-]{1,128}")
_ISO_DATE_PATTERN = re.compile(r"[0-9]{4}-[0-9]{2}-[0-9]{2}")
# "UTC", or IANA-style Area/Location[/Sub]: "Africa/Casablanca", "Etc/GMT+1",
# "America/Port-au-Prince", "America/Argentina/Buenos_Aires". Offsets like "+01:00" are rejected.
_TIME_ZONE_PATTERN = re.compile(r"UTC|[A-Z][A-Za-z]*(?:_[A-Za-z]+)*(?:/[A-Za-z0-9]+(?:[_+-][A-Za-z0-9]+)*){1,2}")
_MAX_TIME_ZONE_LENGTH = 64


class InvalidUsageError(StructuredErrorDetails, ValueError):
    """Raised for invalid usage input: dates, durations, IDs, windows, or inconsistent rows.

    Analyzer-level errors carry a structured ``reason`` and ``record_refs`` when the
    culprit is known (``fortis_ai.schemas.errors``). The message is never public.
    """


class ConflictingEventError(InvalidUsageError):
    """Raised when duplicate events disagree (same event ID, different content; or two
    different event IDs for the same source, device, service and day)."""


class UsageSource(str, Enum):
    """Hypothetical monitoring sources. None is implemented in this milestone."""

    ANDROID_USAGE_STATS = "ANDROID_USAGE_STATS"
    DESKTOP_COMPANION = "DESKTOP_COMPANION"
    TEST_FIXTURE = "TEST_FIXTURE"


class DayCoverage(str, Enum):
    """Whether the device was monitored for the whole local day (as reported by the source)."""

    FULL_DAY = "FULL_DAY"
    PARTIAL_DAY = "PARTIAL_DAY"


class CoverageState(str, Enum):
    """Coverage labels from ARCHITECTURE.md §7.2."""

    UNKNOWN = "UNKNOWN"
    NONE_CONNECTED = "NONE_CONNECTED"
    PARTIAL = "PARTIAL"
    ADEQUATE_FOR_WINDOW = "ADEQUATE_FOR_WINDOW"
    STALE = "STALE"
    REVOKED = "REVOKED"


# --- validation helpers -------------------------------------------------------------

_E = TypeVar("_E", bound=Enum)


def _require_id(name: str, value: object) -> str:
    if not isinstance(value, str) or not _ID_PATTERN.fullmatch(value):
        raise InvalidUsageError(f"{name} must be 1-128 characters from [A-Za-z0-9._:-], got {value!r}.")
    return value


def _parse_day(name: str, value: object) -> date:
    # datetime is a subclass of date; a timestamp is not a calendar day.
    if isinstance(value, datetime):
        raise InvalidUsageError(f"{name} must be a calendar date, not a datetime.")
    if isinstance(value, date):
        return value
    if isinstance(value, str):
        # fromisoformat alone also accepts "20261120" and week dates; require YYYY-MM-DD.
        if not _ISO_DATE_PATTERN.fullmatch(value):
            raise InvalidUsageError(f"{name} must be a date or a 'YYYY-MM-DD' string, got {value!r}.")
        try:
            return date.fromisoformat(value)
        except ValueError as error:
            raise InvalidUsageError(f"{name} {value!r} is not a valid calendar date.") from error
    raise InvalidUsageError(f"{name} must be a date or a 'YYYY-MM-DD' string, not {type(value).__name__}.")


def _parse_optional_day(name: str, value: object) -> date | None:
    return None if value is None else _parse_day(name, value)


def _require_time_zone(name: str, value: object) -> str:
    if (
        not isinstance(value, str)
        or len(value) > _MAX_TIME_ZONE_LENGTH
        or not _TIME_ZONE_PATTERN.fullmatch(value)
    ):
        raise InvalidUsageError(
            f"{name} must be 'UTC' or an IANA time-zone name such as 'Africa/Casablanca', got {value!r}."
        )
    if value not in available_time_zones():
        raise InvalidUsageError(f"{name} {value!r} is not an exact time-zone name in the IANA database (tzdata).")
    return value


def _parse_enum(cls: type[_E], name: str, value: object) -> _E:
    if isinstance(value, cls):
        return value
    if isinstance(value, str):
        try:
            return cls(value)
        except ValueError:
            pass
    allowed = ", ".join(member.value for member in cls)
    raise InvalidUsageError(f"{name} must be one of {allowed}; got {value!r}.")


def _set(obj: object, field: str, value: object) -> None:
    object.__setattr__(obj, field, value)


# --- input types --------------------------------------------------------------------


@dataclass(frozen=True)
class DailyUsageSummary:
    """One aggregated observation: a service's foreground time on one device on one local day.

    ``observed_seconds == 0`` with ``FULL_DAY`` is a verified zero. ``0`` with
    ``PARTIAL_DAY`` only means nothing was seen while monitoring was on.
    """

    event_id: str
    source: UsageSource
    device_id: str
    service_id: str
    day: date
    time_zone: str
    observed_seconds: int
    day_coverage: DayCoverage

    def __post_init__(self) -> None:
        _require_id("event_id", self.event_id)
        _set(self, "source", _parse_enum(UsageSource, "source", self.source))
        _require_id("device_id", self.device_id)
        _require_id("service_id", self.service_id)
        _set(self, "day", _parse_day("day", self.day))
        _require_time_zone("time_zone", self.time_zone)
        seconds = self.observed_seconds
        if isinstance(seconds, bool) or not isinstance(seconds, int):
            raise InvalidUsageError(f"observed_seconds must be an int, not {type(seconds).__name__}.")
        if not 0 <= seconds <= MAX_OBSERVED_SECONDS_PER_DAY:
            raise InvalidUsageError(
                f"observed_seconds must be between 0 and {MAX_OBSERVED_SECONDS_PER_DAY}, got {seconds}."
            )
        _set(self, "day_coverage", _parse_enum(DayCoverage, "day_coverage", self.day_coverage))

    @property
    def device_key(self) -> tuple[str, str]:
        return (self.source.value, self.device_id)

    @property
    def observation_key(self) -> tuple[str, str, str, date]:
        """At most one event may exist per key (no revisions in usage-v1)."""
        return (self.source.value, self.device_id, self.service_id, self.day)


@dataclass(frozen=True)
class SourceCoverage:
    """What one source on one device reports it monitored.

    Observational metadata only — **not proof of consent or device ownership**,
    which the backend verifies (see module docstring).

    - ``monitoring_started_on``: first local day monitoring was on (may be partial).
    - ``synced_through``: last local day the source reports as fully uploaded, or
      ``None`` if unknown. Days after it are *not monitored yet*, not missing.
    - ``revoked_on``: local day monitoring stopped. No activity may be reported on or
      after it. Days from it onward are *not monitored*, not zero.
    """

    source: UsageSource
    device_id: str
    time_zone: str
    monitored_service_ids: frozenset[str]
    monitoring_started_on: date
    synced_through: date | None = None
    revoked_on: date | None = None

    def __post_init__(self) -> None:
        _set(self, "source", _parse_enum(UsageSource, "source", self.source))
        _require_id("device_id", self.device_id)
        _require_time_zone("time_zone", self.time_zone)
        services = self.monitored_service_ids
        if isinstance(services, (str, bytes)) or not isinstance(services, Iterable):
            raise InvalidUsageError("monitored_service_ids must be a collection of service IDs, not a string.")
        services = frozenset(_require_id("monitored service_id", s) for s in services)
        if not services:
            raise InvalidUsageError("monitored_service_ids must not be empty.")
        _set(self, "monitored_service_ids", services)
        start = _parse_day("monitoring_started_on", self.monitoring_started_on)
        synced = _parse_optional_day("synced_through", self.synced_through)
        revoked = _parse_optional_day("revoked_on", self.revoked_on)
        if synced is not None and synced < start:
            raise InvalidUsageError("synced_through must not be before monitoring_started_on (use None if unknown).")
        if revoked is not None and revoked < start:
            raise InvalidUsageError("revoked_on must not be before monitoring_started_on.")
        _set(self, "monitoring_started_on", start)
        _set(self, "synced_through", synced)
        _set(self, "revoked_on", revoked)

    @property
    def device_key(self) -> tuple[str, str]:
        return (self.source.value, self.device_id)

    def monitors(self, day: date) -> bool:
        """Whether ``day`` is inside the declared monitoring period: on or after
        ``monitoring_started_on``, before ``revoked_on``, and not after ``synced_through``."""
        return (
            day >= self.monitoring_started_on
            and (self.revoked_on is None or day < self.revoked_on)
            and (self.synced_through is None or day <= self.synced_through)
        )

    def last_monitored_day(self, window_end: date) -> date | None:
        """Last day (≤ ``window_end``) that can hold observations, or ``None`` if no such
        day exists (e.g. revoked on the day monitoring started, or not started yet).

        Computed without date arithmetic at the calendar limits, so it can't overflow.
        """
        last = window_end
        if self.synced_through is not None:
            last = min(last, self.synced_through)
        if self.revoked_on is not None and self.revoked_on <= last:
            if self.revoked_on <= self.monitoring_started_on:
                return None
            last = self.revoked_on - timedelta(days=1)
        return last if last >= self.monitoring_started_on else None

    def revoked_by(self, day: date) -> bool:
        return self.revoked_on is not None and self.revoked_on <= day


@dataclass(frozen=True)
class ObservationWindow:
    """Inclusive local-date window ``[start, end]`` expressed in ``time_zone``. 1–366 days."""

    start: date
    end: date
    time_zone: str

    def __post_init__(self) -> None:
        start = _parse_day("window start", self.start)
        end = _parse_day("window end", self.end)
        if end < start:
            raise InvalidUsageError("Observation window end must not be before its start.")
        days = (end - start).days + 1
        if days > MAX_WINDOW_DAYS:
            raise InvalidUsageError(f"Observation window is {days} days; the maximum is {MAX_WINDOW_DAYS}.")
        _require_time_zone("window time_zone", self.time_zone)
        _set(self, "start", start)
        _set(self, "end", end)

    @property
    def days(self) -> int:
        return (self.end - self.start).days + 1

    def contains(self, day: date) -> bool:
        return self.start <= day <= self.end

    def iter_days(self) -> Iterable[date]:
        for offset in range(self.days):
            yield self.start + timedelta(days=offset)


@dataclass(frozen=True)
class CoveragePolicy:
    """Explicit, versioned eligibility policy for ``ADEQUATE_FOR_WINDOW``.

    There is **no default policy and no universal threshold**. Without a policy,
    the best coverage state is ``PARTIAL``. ``min_full_day_ratio`` is the share of
    window days that must have full-day monitoring evidence; it must be an exact
    ``Fraction`` in (0, 1], so the threshold is visible and reproducible.
    """

    policy_version: str
    min_full_day_ratio: Fraction

    def __post_init__(self) -> None:
        _require_id("policy_version", self.policy_version)
        ratio = self.min_full_day_ratio
        if not isinstance(ratio, Fraction):
            raise InvalidUsageError(f"min_full_day_ratio must be a fractions.Fraction, not {type(ratio).__name__}.")
        if not 0 < ratio <= 1:
            raise InvalidUsageError("min_full_day_ratio must be greater than 0 and at most 1.")
