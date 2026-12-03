"""Structured, safe error details shared by the Usage and Monitoring domain exceptions.

An exception's message is for developers and logs, and it may contain input values.
It is **never** returned to clients. What a caller may expose is the structured part:

- ``reason``: a stable ``ErrorReason``, or ``None`` when the raise site has none
  (for example, errors raised while an input object is being constructed);
- ``record_refs``: identifiers of the records that caused the error, set **only at
  the raise site, and only when attribution is reliable**. Batch-wide errors, or errors
  without a reliable culprit, have no references; none are ever invented.
- ``refs_truncated``: ``True`` when more than ``MAX_RECORD_REFS`` records were involved.

References are deduplicated, sorted deterministically (kind, source, ID) and capped
at ``MAX_RECORD_REFS``. They only ever hold caller-supplied opaque IDs, already
validated as 1–128 characters from ``[A-Za-z0-9._:-]``: event IDs, subscription IDs
and device IDs. They never hold dates, durations, time zones, amounts or free text.
The backend must supply **pseudonymous** device IDs (never a hardware identifier).

Compatibility: ``InvalidUsageError("message")`` and ``InvalidMonitoringError("message")``
keep working exactly as before (same message, same ``args``), with ``reason=None`` and
no references.
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass
from enum import Enum

__all__ = [
    "ErrorReason",
    "MAX_RECORD_REFS",
    "RecordKind",
    "RecordRef",
    "StructuredErrorDetails",
]

#: Most references carried by one error; the rest are reported through ``refs_truncated``.
MAX_RECORD_REFS = 20


class ErrorReason(str, Enum):
    """Stable reasons for attributable domain errors."""

    # Usage (Milestone 2)
    #: The same event ID was received with different content.
    CONFLICTING_EVENT_CONTENT = "CONFLICTING_EVENT_CONTENT"
    #: Different event IDs report the same source, device, service and day.
    DUPLICATE_OBSERVATION = "DUPLICATE_OBSERVATION"
    #: Two coverage records for one device disagree.
    CONFLICTING_COVERAGE = "CONFLICTING_COVERAGE"
    #: A usage row refers to a device with no coverage record.
    MISSING_COVERAGE = "MISSING_COVERAGE"
    #: A usage row's time zone differs from its device's declared zone.
    TIME_ZONE_MISMATCH = "TIME_ZONE_MISMATCH"
    #: A usage row's service is not monitored on that device.
    UNMONITORED_SERVICE = "UNMONITORED_SERVICE"
    #: A usage row is dated before monitoring started.
    BEFORE_MONITORING_START = "BEFORE_MONITORING_START"
    #: A usage row is dated on or after revocation.
    AFTER_REVOCATION = "AFTER_REVOCATION"
    #: A usage row is dated after the declared sync point.
    AFTER_SYNC_POINT = "AFTER_SYNC_POINT"
    # Monitoring (Milestone 3)
    #: Two schedules for one subscription disagree.
    CONFLICTING_SCHEDULES = "CONFLICTING_SCHEDULES"
    #: Reminder history refers to a subscription that has no schedule.
    UNKNOWN_SUBSCRIPTION_IN_HISTORY = "UNKNOWN_SUBSCRIPTION_IN_HISTORY"
    #: Two history records for one reminder disagree.
    CONFLICTING_HISTORY = "CONFLICTING_HISTORY"
    #: The evaluation date is outside the supported range (no record is at fault).
    AS_OF_OUT_OF_RANGE = "AS_OF_OUT_OF_RANGE"


class RecordKind(str, Enum):
    USAGE_EVENT = "USAGE_EVENT"
    #: A device, identified by ``source`` plus a pseudonymous ``ref_id``.
    DEVICE = "DEVICE"
    SUBSCRIPTION = "SUBSCRIPTION"


@dataclass(frozen=True)
class RecordRef:
    """An opaque reference to one offending record. ``source`` is set for devices only."""

    kind: RecordKind
    ref_id: str
    source: str | None = None


def _sort_key(ref: RecordRef) -> tuple[str, str, str]:
    return (ref.kind.value, ref.source or "", ref.ref_id)


class StructuredErrorDetails(Exception):
    """Mixin base adding ``reason``, ``record_refs`` and ``refs_truncated``.

    Pickling keeps the details (``BaseException`` pickles the instance ``__dict__``).
    """

    reason: ErrorReason | None
    record_refs: tuple[RecordRef, ...]
    refs_truncated: bool

    def __init__(
        self,
        message: str = "",
        *,
        reason: ErrorReason | None = None,
        record_refs: Iterable[RecordRef] = (),
    ) -> None:
        super().__init__(message)
        refs = sorted(set(record_refs), key=_sort_key)
        self.reason = reason
        self.record_refs = tuple(refs[:MAX_RECORD_REFS])
        self.refs_truncated = len(refs) > MAX_RECORD_REFS
