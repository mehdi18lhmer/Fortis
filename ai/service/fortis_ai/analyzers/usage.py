"""Usage Analyzer — Milestone 2: observed usage, coverage and cross-device bounds.

Deterministic and pure: no I/O, no persistence, no collectors (ARCHITECTURE.md §3,
§7.2, §8.2, §19 rule 6; ADR 0003).

What the results mean
---------------------
- Figures describe **observed** activity on **connected, monitored devices** only.
  They never prove non-use: a missing day is unknown, and devices Fortis doesn't
  monitor are invisible (``COVERAGE_LIMITED_TO_CONNECTED_DEVICES`` is always set).
- Nothing here infers payment, a paid plan, or subscription state.
- When there are no observations, totals and day counts are ``None``, not ``0``.

Cross-device totals
-------------------
The cross-device total is defined as **wall-clock seconds during which at least
one monitored device had the service active**. Inputs are daily aggregates, so
simultaneous use on two devices cannot be seen. Hence:

- ``exact_seconds`` is set only when no local day has activity on two or more
  devices (a single device, or devices active on different days), and every
  contributing device reports days in the **window's** time zone. Different days
  are then disjoint periods, so the sum is exact.
- Otherwise ``exact_seconds`` is ``None`` and only bounds are given:
  - lower bound: per day, the largest single-device total (as if all use overlapped);
  - upper bound: per day, the sum across devices, capped at 86,400 s (as if none did).
- If any contributing device is in a different time zone from the window (or from
  another device), local days can't be aligned: lower = largest device total,
  upper = sum of device totals, and cross-device day counts are ``None`` — even
  for a single device, because its dates don't line up with the window's edges.

What "exact" and the bounds refer to (``observation_scope``)
-------------------------------------------------------------
- Figures cover only the **included observations**: rows whose device-local date
  is between ``window.start`` and ``window.end``. "Exact" means exact for the union
  of those observations — never the user's real total, since missing days and
  unmonitored devices are not included.
- ``WINDOW_TIME_ZONE``: every included row is dated in the window's zone, so the
  included rows are exactly the activity inside the window.
- ``DEVICE_LOCAL_DATES`` (status ``TIME_ZONES_DIFFER``): some rows are selected by
  their own zone's dates. Seen in the window's zone, they may include activity just
  outside the window and leave out activity just inside it, so the bounds are bounds
  on the included observations, **not** on activity inside the window.

Identifier assumptions
----------------------
Rows are grouped by exact ``service_id``: it must mean the same service on every
device and source (the backend canonicalizes package names and aliases). Event IDs
must be unique across devices and sources. See ``fortis_ai.schemas.usage``.

Coverage aggregation
--------------------
Device-level states are kept as reported. The service-level state is **not** the
worst device state: a device revoked in the past does not invalidate a current,
fresh device. Historical gaps are reported separately (``coverage_gaps``,
``HISTORICAL_SOURCE_REVOKED``). See ``_service_state`` for the exact rules.
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date, timedelta
from enum import Enum
from fractions import Fraction

from fortis_ai.schemas.errors import ErrorReason, RecordKind, RecordRef
from fortis_ai.schemas.usage import (
    MAX_OBSERVED_SECONDS_PER_DAY,
    ConflictingEventError,
    CoveragePolicy,
    CoverageState,
    DailyUsageSummary,
    DayCoverage,
    InvalidUsageError,
    ObservationWindow,
    SourceCoverage,
    _require_id,
)

__all__ = [
    "ANALYZER_VERSION",
    "CrossDeviceUsage",
    "DateRange",
    "DeviceUsage",
    "ObservationScope",
    "OverlapStatus",
    "ServiceUsage",
    "UsageLimitation",
    "UsageReport",
    "analyze_usage",
]

#: Stored with any persisted result so it can be traced to this logic (§6 schema rules).
ANALYZER_VERSION = "usage-v1"


class OverlapStatus(str, Enum):
    NO_OBSERVATIONS = "NO_OBSERVATIONS"
    SINGLE_DEVICE = "SINGLE_DEVICE"
    NO_SHARED_ACTIVE_DAYS = "NO_SHARED_ACTIVE_DAYS"
    UNDETERMINED = "UNDETERMINED"
    TIME_ZONES_DIFFER = "TIME_ZONES_DIFFER"


class ObservationScope(str, Enum):
    """Which observations cross-device figures describe (see module docstring)."""

    #: All included rows are dated in the window's time zone: they are the activity inside the window.
    WINDOW_TIME_ZONE = "WINDOW_TIME_ZONE"
    #: Some rows are selected by another zone's local dates: figures describe those rows,
    #: not necessarily activity inside the window as seen in the window's time zone.
    DEVICE_LOCAL_DATES = "DEVICE_LOCAL_DATES"


class UsageLimitation(str, Enum):
    """Machine-readable caveats. Order of declaration is the order in results."""

    COVERAGE_LIMITED_TO_CONNECTED_DEVICES = "COVERAGE_LIMITED_TO_CONNECTED_DEVICES"
    NO_OBSERVATIONS = "NO_OBSERVATIONS"
    WINDOW_NOT_FULLY_OBSERVED = "WINDOW_NOT_FULLY_OBSERVED"
    MISSING_DAYS_PRESENT = "MISSING_DAYS_PRESENT"
    NOT_MONITORED_DAYS_PRESENT = "NOT_MONITORED_DAYS_PRESENT"
    PARTIAL_DAYS_PRESENT = "PARTIAL_DAYS_PRESENT"
    CROSS_DEVICE_TOTAL_UNCERTAIN = "CROSS_DEVICE_TOTAL_UNCERTAIN"
    SOURCE_STALE = "SOURCE_STALE"
    SYNC_STATUS_UNKNOWN = "SYNC_STATUS_UNKNOWN"
    SOURCE_REVOKED = "SOURCE_REVOKED"
    HISTORICAL_SOURCE_REVOKED = "HISTORICAL_SOURCE_REVOKED"
    TIME_ZONE_MISMATCH = "TIME_ZONE_MISMATCH"
    NO_ADEQUACY_POLICY = "NO_ADEQUACY_POLICY"


_LIMITATION_ORDER = {member: index for index, member in enumerate(UsageLimitation)}

_CROSS_DEVICE_ASSUMPTIONS = {
    OverlapStatus.NO_OBSERVATIONS: "No observations from any monitored device in the window.",
    OverlapStatus.SINGLE_DEVICE: (
        "Only one device has observations in the window's time zone; the total is exact for the included "
        "observations, not for unmonitored days or devices."
    ),
    OverlapStatus.NO_SHARED_ACTIVE_DAYS: (
        "Devices were active on different local days in the window's time zone; days are disjoint, so the sum "
        "is exact for the included observations, not for unmonitored days or devices."
    ),
    OverlapStatus.UNDETERMINED: (
        "Several devices were active on the same local day and daily totals can't show overlap. "
        "Lower bound: per day, the largest device total. Upper bound: per day, the sum, capped at 86,400 s. "
        "Both bound the included observations only."
    ),
    OverlapStatus.TIME_ZONES_DIFFER: (
        "At least one device reports local days in a time zone other than the window's, so days can't be "
        "aligned across devices or with the window edges. Rows were selected by each device's own local "
        "dates, so the bounds refer to those included observations, not necessarily to activity inside the "
        "window in the window's time zone. Lower bound: the largest device total. Upper bound: the sum of "
        "device totals."
    ),
}


@dataclass(frozen=True)
class DateRange:
    """Inclusive range of local dates."""

    start: date
    end: date


@dataclass(frozen=True)
class DeviceUsage:
    """Observed usage of one service on one device, over the window's dates.

    Each window day falls in exactly one class:
    ``active_days`` (rows with > 0 s) + ``verified_zero_days`` (0 s, full day) +
    ``partial_zero_days`` (0 s, partial day) + ``missing_days`` (monitored period,
    no row) + ``not_monitored_days`` (before start, after sync, on/after revocation)
    == ``window_days``. ``active_days`` and ``observed_seconds_total`` are ``None``
    when there are no observed days.
    """

    source: str
    device_id: str
    time_zone: str
    time_zone_matches_window: bool
    coverage_state: CoverageState
    monitoring_started_on: date
    synced_through: date | None
    revoked_on: date | None
    window_days: int
    observed_days: int
    full_days: int
    partial_days: int
    active_days: int | None
    verified_zero_days: int
    partial_zero_days: int
    missing_days: int
    not_monitored_days: int
    observed_seconds_total: int | None
    last_active_day: date | None
    observed_day_ratio: Fraction
    full_day_ratio: Fraction
    evidence_event_ids: tuple[str, ...]


@dataclass(frozen=True)
class CrossDeviceUsage:
    """Usage across devices, over the **included observations** only.

    ``exact_seconds`` is ``None`` unless exactness is established; it is then exact
    for the included observations, not the user's real total. ``observation_scope``
    says whether the included rows are the activity inside the window
    (``WINDOW_TIME_ZONE``) or rows selected by other zones' local dates
    (``DEVICE_LOCAL_DATES``); it is ``None`` when there are no observations.
    """

    overlap_status: OverlapStatus
    total_is_exact: bool
    exact_seconds: int | None
    lower_bound_seconds: int | None
    upper_bound_seconds: int | None
    active_days: int | None
    observed_days: int | None
    last_active_day: date | None
    assumption: str
    observation_scope: ObservationScope | None


@dataclass(frozen=True)
class ServiceUsage:
    """Usage evidence for one service. Not a statement about payment or non-use."""

    service_id: str
    coverage_state: CoverageState
    limitations: tuple[UsageLimitation, ...]
    devices: tuple[DeviceUsage, ...]
    cross_device: CrossDeviceUsage
    #: Window days with no full-day observation from any device in the window's time zone.
    coverage_gaps: tuple[DateRange, ...]
    #: Share of window days fully observed by at least one same-zone device; None if no such device.
    full_day_ratio: Fraction | None
    evidence_event_ids: tuple[str, ...]


@dataclass(frozen=True)
class UsageReport:
    analyzer_version: str
    window: ObservationWindow
    policy_version: str | None
    services: tuple[ServiceUsage, ...]
    duplicates_ignored: int
    outside_window_ignored: int

    def service(self, service_id: str) -> ServiceUsage:
        for item in self.services:
            if item.service_id == service_id:
                return item
        raise KeyError(service_id)


# --- input validation and deduplication -----------------------------------------------


def _index_coverage(coverage: Iterable[SourceCoverage]) -> dict[tuple[str, str], SourceCoverage]:
    """One record per (source, device). Identical repeats are tolerated; conflicting ones are
    rejected, naming the smallest conflicting device key so the error is order-independent."""
    index: dict[tuple[str, str], SourceCoverage] = {}
    conflicting: set[tuple[str, str]] = set()
    for item in coverage:
        if not isinstance(item, SourceCoverage):
            raise TypeError(f"coverage items must be SourceCoverage, got {type(item).__name__}.")
        existing = index.get(item.device_key)
        if existing is None:
            index[item.device_key] = item
        elif existing != item:
            conflicting.add(item.device_key)
    if conflicting:
        raise InvalidUsageError(
            f"Conflicting coverage metadata for device {min(conflicting)}.",
            reason=ErrorReason.CONFLICTING_COVERAGE,
            record_refs=(RecordRef(RecordKind.DEVICE, device_id, source) for source, device_id in conflicting),
        )
    return index


def _deduplicate(summaries: Iterable[DailyUsageSummary]) -> tuple[list[DailyUsageSummary], int]:
    """Collapse identical retries; reject conflicting ones. Order-independent."""
    by_event: dict[str, DailyUsageSummary] = {}
    conflicting: set[str] = set()
    duplicates = 0
    for item in summaries:
        if not isinstance(item, DailyUsageSummary):
            raise TypeError(f"summaries must be DailyUsageSummary, got {type(item).__name__}.")
        existing = by_event.get(item.event_id)
        if existing is None:
            by_event[item.event_id] = item
        elif existing == item:
            duplicates += 1
        else:
            conflicting.add(item.event_id)
    if conflicting:
        raise ConflictingEventError(
            f"Event ID {min(conflicting)!r} was received with different content; refusing to choose one.",
            reason=ErrorReason.CONFLICTING_EVENT_CONTENT,
            record_refs=(RecordRef(RecordKind.USAGE_EVENT, event_id) for event_id in conflicting),
        )

    unique = sorted(by_event.values(), key=lambda s: s.event_id)
    by_key: dict[tuple[str, str, str, date], list[str]] = {}
    for item in unique:
        by_key.setdefault(item.observation_key, []).append(item.event_id)
    clashes = sorted(ids for ids in by_key.values() if len(ids) > 1)
    if clashes:
        raise ConflictingEventError(
            f"Events {clashes[0]} report the same source, device, service and day; "
            "corrections/revisions are not supported in usage-v1.",
            reason=ErrorReason.DUPLICATE_OBSERVATION,
            record_refs=(RecordRef(RecordKind.USAGE_EVENT, event_id) for ids in clashes for event_id in ids),
        )
    return unique, duplicates


def _consistency_problem(
    item: DailyUsageSummary, index: dict[tuple[str, str], SourceCoverage]
) -> tuple[ErrorReason, str] | None:
    """The first rule ``item`` breaks, as (reason, internal message), or ``None``."""
    cov = index.get(item.device_key)
    where = f"event {item.event_id!r}"
    if cov is None:
        return ErrorReason.MISSING_COVERAGE, f"{where}: no SourceCoverage for device {item.device_key}."
    if item.time_zone != cov.time_zone:
        return ErrorReason.TIME_ZONE_MISMATCH, (
            f"{where}: time zone {item.time_zone!r} differs from the device's declared {cov.time_zone!r}; "
            "zone changes are not supported in usage-v1."
        )
    if item.service_id not in cov.monitored_service_ids:
        return ErrorReason.UNMONITORED_SERVICE, (
            f"{where}: service {item.service_id!r} is not in the device's monitored services."
        )
    if item.day < cov.monitoring_started_on:
        return ErrorReason.BEFORE_MONITORING_START, (
            f"{where}: day {item.day} is before monitoring started ({cov.monitoring_started_on})."
        )
    if cov.revoked_on is not None and item.day >= cov.revoked_on:
        return ErrorReason.AFTER_REVOCATION, f"{where}: day {item.day} is on or after revocation ({cov.revoked_on})."
    if cov.synced_through is not None and item.day > cov.synced_through:
        return ErrorReason.AFTER_SYNC_POINT, (
            f"{where}: day {item.day} is after the declared sync point ({cov.synced_through})."
        )
    return None


def _check_consistency(unique: list[DailyUsageSummary], index: dict[tuple[str, str], SourceCoverage]) -> None:
    """Reject rows inconsistent with their coverage metadata.

    ``unique`` is sorted by event ID, so the reported reason and message are those of
    the smallest failing event ID. The references list every event failing for that
    **same** reason (each event is attributed by the rule it breaks first).
    """
    failures = [(item, problem) for item in unique if (problem := _consistency_problem(item, index)) is not None]
    if not failures:
        return
    reason, message = failures[0][1]
    raise InvalidUsageError(
        message,
        reason=reason,
        record_refs=(
            RecordRef(RecordKind.USAGE_EVENT, item.event_id) for item, (other, _) in failures if other is reason
        ),
    )


# --- per-device ------------------------------------------------------------------------


def _device_state(cov: SourceCoverage, window: ObservationWindow, full_days: int, policy: CoveragePolicy | None):
    if cov.revoked_by(window.end):
        return CoverageState.REVOKED
    if cov.monitoring_started_on > window.end:
        return CoverageState.NONE_CONNECTED
    if cov.synced_through is None:
        return CoverageState.UNKNOWN
    if cov.synced_through < window.end:
        return CoverageState.STALE
    if (
        policy is not None
        and cov.time_zone == window.time_zone
        and Fraction(full_days, window.days) >= policy.min_full_day_ratio
    ):
        return CoverageState.ADEQUATE_FOR_WINDOW
    return CoverageState.PARTIAL


def _device_usage(
    cov: SourceCoverage,
    rows: dict[date, DailyUsageSummary],
    window: ObservationWindow,
    policy: CoveragePolicy | None,
) -> DeviceUsage:
    active = verified_zero = partial_zero = missing = not_monitored = full = partial = 0
    seconds = 0
    last_active: date | None = None
    for day in window.iter_days():
        row = rows.get(day)
        if row is None:
            if cov.monitors(day):
                missing += 1
            else:
                not_monitored += 1
            continue
        seconds += row.observed_seconds
        if row.day_coverage is DayCoverage.FULL_DAY:
            full += 1
        else:
            partial += 1
        if row.observed_seconds > 0:
            active += 1
            last_active = day
        elif row.day_coverage is DayCoverage.FULL_DAY:
            verified_zero += 1
        else:
            partial_zero += 1
    observed = len(rows)
    return DeviceUsage(
        source=cov.source.value,
        device_id=cov.device_id,
        time_zone=cov.time_zone,
        time_zone_matches_window=cov.time_zone == window.time_zone,
        coverage_state=_device_state(cov, window, full, policy),
        monitoring_started_on=cov.monitoring_started_on,
        synced_through=cov.synced_through,
        revoked_on=cov.revoked_on,
        window_days=window.days,
        observed_days=observed,
        full_days=full,
        partial_days=partial,
        active_days=active if observed else None,
        verified_zero_days=verified_zero,
        partial_zero_days=partial_zero,
        missing_days=missing,
        not_monitored_days=not_monitored,
        observed_seconds_total=seconds if observed else None,
        last_active_day=last_active,
        observed_day_ratio=Fraction(observed, window.days),
        full_day_ratio=Fraction(full, window.days),
        evidence_event_ids=tuple(sorted(r.event_id for r in rows.values())),
    )


# --- per-service -----------------------------------------------------------------------


def _service_state(
    covering: list[SourceCoverage],
    window: ObservationWindow,
    union_full_days: int,
    policy: CoveragePolicy | None,
) -> CoverageState:
    """Service-level coverage over devices in the window's time zone ("eligible").

    1. No device lists the service: NONE_CONNECTED.
    2. Devices exist but none is in the window's time zone: UNKNOWN.
    3. No eligible device is *current* (started by window end, not revoked by it):
       REVOKED if one was revoked, else NONE_CONNECTED.
    4. No current device is synced through the window end: UNKNOWN if none reports a
       sync point, else STALE.
    5. Otherwise, using full-day evidence from **all** eligible devices (including past
       ones): ADEQUATE_FOR_WINDOW only if an explicit policy is met; else PARTIAL.
    """
    if not covering:
        return CoverageState.NONE_CONNECTED
    eligible = [c for c in covering if c.time_zone == window.time_zone]
    if not eligible:
        return CoverageState.UNKNOWN
    current = [c for c in eligible if not c.revoked_by(window.end) and c.monitoring_started_on <= window.end]
    if not current:
        return CoverageState.REVOKED if any(c.revoked_by(window.end) for c in eligible) else CoverageState.NONE_CONNECTED
    fresh = [c for c in current if c.synced_through is not None and c.synced_through >= window.end]
    if not fresh:
        return CoverageState.UNKNOWN if all(c.synced_through is None for c in current) else CoverageState.STALE
    if policy is not None and Fraction(union_full_days, window.days) >= policy.min_full_day_ratio:
        return CoverageState.ADEQUATE_FOR_WINDOW
    return CoverageState.PARTIAL


def _ranges(days: list[date]) -> tuple[DateRange, ...]:
    ranges: list[DateRange] = []
    for day in sorted(days):
        if ranges and ranges[-1].end + timedelta(days=1) == day:
            ranges[-1] = DateRange(ranges[-1].start, day)
        else:
            ranges.append(DateRange(day, day))
    return tuple(ranges)


def _cross_device(
    devices: list[DeviceUsage],
    rows_by_device: dict[tuple[str, str], dict[date, DailyUsageSummary]],
    window: ObservationWindow,
) -> CrossDeviceUsage:
    contributing = [d for d in devices if d.observed_days > 0]
    if not contributing:
        status = OverlapStatus.NO_OBSERVATIONS
        return CrossDeviceUsage(
            status, False, None, None, None, None, None, None, _CROSS_DEVICE_ASSUMPTIONS[status], None
        )

    totals = [d.observed_seconds_total or 0 for d in contributing]
    # Exactness needs every contributing device to report days in the window's own zone:
    # otherwise devices can't be aligned with each other or with the window's edges.
    if {d.time_zone for d in contributing} != {window.time_zone}:
        status = OverlapStatus.TIME_ZONES_DIFFER
        return CrossDeviceUsage(
            overlap_status=status,
            total_is_exact=False,
            exact_seconds=None,
            lower_bound_seconds=max(totals),
            upper_bound_seconds=sum(totals),
            active_days=None,
            observed_days=None,
            last_active_day=None,
            assumption=_CROSS_DEVICE_ASSUMPTIONS[status],
            observation_scope=ObservationScope.DEVICE_LOCAL_DATES,
        )

    active_by_day: dict[date, list[int]] = {}
    observed_days: set[date] = set()
    for d in contributing:
        for day, row in rows_by_device[(d.source, d.device_id)].items():
            observed_days.add(day)
            if row.observed_seconds > 0:
                active_by_day.setdefault(day, []).append(row.observed_seconds)

    lower = sum(max(v) for v in active_by_day.values())
    upper = sum(min(sum(v), MAX_OBSERVED_SECONDS_PER_DAY) for v in active_by_day.values())
    if len(contributing) == 1:
        status = OverlapStatus.SINGLE_DEVICE
    elif all(len(v) == 1 for v in active_by_day.values()):
        status = OverlapStatus.NO_SHARED_ACTIVE_DAYS
    else:
        status = OverlapStatus.UNDETERMINED
    exact = status is not OverlapStatus.UNDETERMINED
    return CrossDeviceUsage(
        overlap_status=status,
        total_is_exact=exact,
        exact_seconds=lower if exact else None,  # lower == upper when exact
        lower_bound_seconds=lower,
        upper_bound_seconds=upper,
        active_days=len(active_by_day),
        observed_days=len(observed_days),
        last_active_day=max(active_by_day) if active_by_day else None,
        assumption=_CROSS_DEVICE_ASSUMPTIONS[status],
        observation_scope=ObservationScope.WINDOW_TIME_ZONE,
    )


def _service_usage(
    service_id: str,
    covering: list[SourceCoverage],
    rows: dict[tuple[str, str], dict[date, DailyUsageSummary]],
    window: ObservationWindow,
    policy: CoveragePolicy | None,
) -> ServiceUsage:
    devices = [_device_usage(c, rows.get(c.device_key, {}), window, policy) for c in covering]

    eligible_rows = [rows.get(c.device_key, {}) for c in covering if c.time_zone == window.time_zone]
    has_eligible = any(c.time_zone == window.time_zone for c in covering)
    full_days = {
        day for device_rows in eligible_rows for day, r in device_rows.items() if r.day_coverage is DayCoverage.FULL_DAY
    }
    gaps = _ranges([day for day in window.iter_days() if day not in full_days])
    state = _service_state(covering, window, len(full_days), policy)
    cross = _cross_device(devices, rows, window)

    found: set[UsageLimitation] = {UsageLimitation.COVERAGE_LIMITED_TO_CONNECTED_DEVICES}
    if all(d.observed_days == 0 for d in devices):
        found.add(UsageLimitation.NO_OBSERVATIONS)
    if gaps:
        found.add(UsageLimitation.WINDOW_NOT_FULLY_OBSERVED)
    if any(d.missing_days for d in devices):
        found.add(UsageLimitation.MISSING_DAYS_PRESENT)
    if any(d.not_monitored_days for d in devices):
        found.add(UsageLimitation.NOT_MONITORED_DAYS_PRESENT)
    if any(d.partial_days for d in devices):
        found.add(UsageLimitation.PARTIAL_DAYS_PRESENT)
    if cross.overlap_status in (OverlapStatus.UNDETERMINED, OverlapStatus.TIME_ZONES_DIFFER):
        found.add(UsageLimitation.CROSS_DEVICE_TOTAL_UNCERTAIN)
    if any(d.coverage_state is CoverageState.STALE for d in devices):
        found.add(UsageLimitation.SOURCE_STALE)
    if any(d.coverage_state is CoverageState.UNKNOWN for d in devices):
        found.add(UsageLimitation.SYNC_STATUS_UNKNOWN)
    if any(d.coverage_state is CoverageState.REVOKED for d in devices):
        found.add(
            UsageLimitation.SOURCE_REVOKED
            if state is CoverageState.REVOKED
            else UsageLimitation.HISTORICAL_SOURCE_REVOKED
        )
    if any(not d.time_zone_matches_window for d in devices):
        found.add(UsageLimitation.TIME_ZONE_MISMATCH)
    if policy is None and covering:
        found.add(UsageLimitation.NO_ADEQUACY_POLICY)

    return ServiceUsage(
        service_id=service_id,
        coverage_state=state,
        limitations=tuple(sorted(found, key=_LIMITATION_ORDER.__getitem__)),
        devices=tuple(devices),
        cross_device=cross,
        coverage_gaps=gaps,
        full_day_ratio=Fraction(len(full_days), window.days) if has_eligible else None,
        evidence_event_ids=tuple(sorted(e for d in devices for e in d.evidence_event_ids)),
    )


# --- entry point -----------------------------------------------------------------------


def analyze_usage(
    summaries: Iterable[DailyUsageSummary],
    coverage: Iterable[SourceCoverage],
    window: ObservationWindow,
    policy: CoveragePolicy | None = None,
    service_ids: Iterable[str] = (),
) -> UsageReport:
    """Analyze observed usage per service over ``window``.

    Args:
        summaries: daily usage rows. Identical retries (same event ID and content) are
            counted once; conflicting duplicates raise ``ConflictingEventError``.
        coverage: one ``SourceCoverage`` per (source, device). Observational metadata,
            not proof of consent (the backend enforces consent and ownership).
        window: inclusive local-date window with its time zone.
        policy: optional explicit eligibility policy for ``ADEQUATE_FOR_WINDOW``.
        service_ids: extra services to report even with no coverage (they come out as
            ``NONE_CONNECTED``). Services in coverage metadata are always reported.

    Rows outside the window are validated and deduplicated, then left out and counted
    in ``outside_window_ignored``. The result does not depend on input order.

    Raises:
        InvalidUsageError: rows inconsistent with coverage metadata (unknown device,
            unmonitored service, time-zone change, day before monitoring started, on or
            after revocation, or after the declared sync point), or conflicting metadata.
        ConflictingEventError: conflicting duplicate events.
        TypeError: wrong input types.
    """
    if not isinstance(window, ObservationWindow):
        raise TypeError("window must be an ObservationWindow.")
    if policy is not None and not isinstance(policy, CoveragePolicy):
        raise TypeError("policy must be a CoveragePolicy or None.")
    if isinstance(service_ids, str):
        raise TypeError("service_ids must be a collection of IDs, not a string.")
    requested = {_require_id("service_id", s) for s in service_ids}

    index = _index_coverage(coverage)
    unique, duplicates = _deduplicate(summaries)
    _check_consistency(unique, index)  # sorted by event ID, so the error is deterministic

    in_window = [s for s in unique if window.contains(s.day)]
    outside = len(unique) - len(in_window)

    rows: dict[str, dict[tuple[str, str], dict[date, DailyUsageSummary]]] = {}
    for item in in_window:
        rows.setdefault(item.service_id, {}).setdefault(item.device_key, {})[item.day] = item

    services = requested | {s for cov in index.values() for s in cov.monitored_service_ids}
    results = []
    for service_id in sorted(services):
        covering = sorted(
            (c for c in index.values() if service_id in c.monitored_service_ids), key=lambda c: c.device_key
        )
        results.append(_service_usage(service_id, covering, rows.get(service_id, {}), window, policy))

    return UsageReport(
        analyzer_version=ANALYZER_VERSION,
        window=window,
        policy_version=policy.policy_version if policy else None,
        services=tuple(results),
        duplicates_ignored=duplicates,
        outside_window_ignored=outside,
    )
