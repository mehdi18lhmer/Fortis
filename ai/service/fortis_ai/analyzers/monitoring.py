"""Monitoring Engine — Milestone 3: renewal and trial-end reminder candidates.

A pure, deterministic **planner** (ARCHITECTURE.md §3, §8.3, §14; ADR 0003). Given
validated subscription schedules, explicit alert preferences, structured reminder
history and an explicit evaluation date, it decides which reminders are due **now**.
It does not send, schedule, persist or deliver anything, and never reads the clock.

What it never claims
--------------------
- No charge, renewal, cancellation or trial conversion is inferred. A reminder says a
  renewal is *expected* or a trial *ends* on a date, with the date's basis.
- Estimated dates are labelled ``ESTIMATED``; they never become "stated" or
  "confirmed". By default they produce no candidates (``allow_estimated_dates=False``).
- Unknown dates never produce reminders. A target date in the past produces none
  either: it is reported as ``TARGET_DATE_PASSED``, not as "renewed".
- A delivered reminder cannot be recalled. Supersession only applies to ``QUEUED``
  reminders; delivered ones are reported, never "withdrawn".

Due reminders and late runs
---------------------------
For a target date T and a lead L, the reminder's fire date is ``T - L``. On
``as_of`` (with ``as_of <= T``), the leads whose fire date is on or before ``as_of``
are *due*. At most **one** candidate is produced: the most recent due lead (the
smallest L). If its fire date is before ``as_of`` it is a catch-up. Older due leads
are skipped (``OLDER_LEADS_SKIPPED``), and queued reminders for them are superseded.
Later leads (fire date after ``as_of``) are kept: ``next_check_on`` is the earliest
of them not already in history.

Deduplication
-------------
A reminder's identity is ``(user_ref, subscription_id, kind, target_date, lead_days)``.
History is matched on the structured fields of ``ReminderRecord``; ``dedup_key`` is
an opaque, deterministic string derived from the identity for the backend to store.
It is never parsed. Re-running with the same inputs gives the same candidates and
keys; passing the reminders back as history gives no repeats.

Changed dates (V1: one relevant upcoming occurrence)
-----------------------------------------------------
V1 assumes **one relevant upcoming occurrence** per subscription and kind: the current
target. History has no occurrence IDs, so another target date found in history for
the same subscription and kind is classified only by where it falls relative to
``as_of``:

- **After ``as_of``**: an upcoming date that is no longer the target, so a **date
  correction**. Flagged ``TARGET_DATE_CHANGED`` and listed in
  ``previous_target_dates``. Queued reminders for it are superseded with reason
  ``TARGET_DATE_CHANGED``. Delivered ones are listed in
  ``delivered_for_previous_targets``.
- **On ``as_of``**: ambiguous. It may be a billing cycle that rolled today (the
  renewal receipt arrived and the next date was set) or a correction away from
  today. It is **not** reported as a correction. A queued reminder for it is still
  withdrawn, with the neutral reason ``OCCURRENCE_NO_LONGER_CURRENT``, so a possibly
  wrong "renews today" isn't sent.
- **Before ``as_of``**: a past occurrence, such as a previous billing cycle. Not a
  correction. A still-queued reminder for it is stale and is superseded with reason
  ``TARGET_DATE_PASSED``.

The new target gets its own reminders. The engine never produces reminders for a
second, later occurrence, so a backend that queued reminders for two future cycles
would see the later one treated as a correction (unsupported in V1).

User scoping and concurrency
----------------------------
``history`` must contain only reminders of the user identified by ``user_ref``, and
the backend must scope it to the authenticated user; ``ReminderRecord`` carries no
user field, so this engine **can't verify who owns a record**. A deduplication key
makes a reminder identifiable and a rerun idempotent, but **it does not by itself
guarantee exactly-once delivery**. Two concurrent workers evaluating the same history
produce the same candidate. The backend (Spring Boot) has to:
- enforce a database unique constraint on the **structured identity**: user,
  subscription, alert kind, target date and lead days. ``dedup_key`` embeds
  ``ENGINE_VERSION`` and ``user_ref``, so a constraint on that string alone would let a
  delivered reminder be sent again after a version bump or a ``user_ref`` change;
- keep ``user_ref`` stable for the user;
- write the notification row and its outbox event in **one transaction**;
- treat delivery-provider retries as at-least-once. The unique constraint plus outbox
  prevents duplicate *rows*; it can't make external delivery exactly-once (a crash
  after the provider accepts a message but before it is marked sent can repeat it).
"""

from __future__ import annotations

from collections.abc import Iterable
from dataclasses import dataclass
from datetime import date, timedelta
from enum import Enum

from fortis_ai.schemas.errors import ErrorReason, RecordKind, RecordRef
from fortis_ai.schemas.monitoring import (
    MIN_AS_OF,
    AlertPreferences,
    DateBasis,
    DeliveryStatus,
    InvalidMonitoringError,
    ReminderKind,
    ReminderRecord,
    SubscriptionSchedule,
    SubscriptionState,
    _day,
    _id,
)

__all__ = [
    "AlertCandidate",
    "ENGINE_VERSION",
    "MonitoringFlag",
    "MonitoringReport",
    "MonitoringStatus",
    "PlanOutcome",
    "SupersededReminder",
    "SupersessionReason",
    "dedup_key",
    "evaluate_monitoring",
]

#: Stored with any persisted candidate so it can be traced to this logic (§6 schema rules).
ENGINE_VERSION = "monitoring-v1"

_RENEWAL_STATES = {
    SubscriptionState.CONFIRMED_BILLING,
    SubscriptionState.LIKELY,
    SubscriptionState.CANCELLATION_REQUESTED,
}


class PlanOutcome(str, Enum):
    CANDIDATE_DUE = "CANDIDATE_DUE"
    ALREADY_DELIVERED = "ALREADY_DELIVERED"
    ALREADY_QUEUED = "ALREADY_QUEUED"
    SCHEDULED_LATER = "SCHEDULED_LATER"
    TARGET_DATE_PASSED = "TARGET_DATE_PASSED"
    NO_DATE = "NO_DATE"
    ESTIMATED_DATE_SUPPRESSED = "ESTIMATED_DATE_SUPPRESSED"
    NOT_ELIGIBLE_STATE = "NOT_ELIGIBLE_STATE"
    NO_LEAD_DAYS_CONFIGURED = "NO_LEAD_DAYS_CONFIGURED"


class MonitoringFlag(str, Enum):
    """Caveats attached to statuses and candidates. Declaration order is output order."""

    #: The user asked to cancel; that is not a confirmed cancellation, so a renewal may still happen.
    CANCELLATION_UNCONFIRMED = "CANCELLATION_UNCONFIRMED"
    #: The target date is an estimate, not stated on evidence or by the user.
    ESTIMATED_DATE = "ESTIMATED_DATE"
    #: Whether the trial converts to a paid plan is not known; no charge is implied.
    TRIAL_CONVERSION_UNKNOWN = "TRIAL_CONVERSION_UNKNOWN"
    #: The subscription is in TRIAL: a renewal date, if present, is not used.
    RENEWAL_DATE_NOT_USED_DURING_TRIAL = "RENEWAL_DATE_NOT_USED_DURING_TRIAL"
    #: The zone the stated date is expressed in is unknown.
    BILLING_DATE_ZONE_UNKNOWN = "BILLING_DATE_ZONE_UNKNOWN"
    #: The stated date's zone differs from the user's zone; dates were not converted.
    BILLING_DATE_ZONE_DIFFERS = "BILLING_DATE_ZONE_DIFFERS"
    #: The reminder's fire date is before as_of (late evaluation).
    CATCH_UP = "CATCH_UP"
    #: Earlier due leads were not produced because a more recent lead is due.
    OLDER_LEADS_SKIPPED = "OLDER_LEADS_SKIPPED"
    #: History holds reminders for a different target date after as_of (a date correction).
    TARGET_DATE_CHANGED = "TARGET_DATE_CHANGED"
    #: A reminder for a previous target date was already delivered and cannot be recalled.
    PREVIOUS_REMINDER_ALREADY_DELIVERED = "PREVIOUS_REMINDER_ALREADY_DELIVERED"


class SupersessionReason(str, Enum):
    TARGET_DATE_CHANGED = "TARGET_DATE_CHANGED"
    TARGET_DATE_PASSED = "TARGET_DATE_PASSED"
    #: Its target is as_of but no longer current: a cycle rolled today, or a correction (ambiguous).
    OCCURRENCE_NO_LONGER_CURRENT = "OCCURRENCE_NO_LONGER_CURRENT"
    DATE_NO_LONGER_KNOWN = "DATE_NO_LONGER_KNOWN"
    ESTIMATED_DATE_SUPPRESSED = "ESTIMATED_DATE_SUPPRESSED"
    SUBSCRIPTION_NOT_ELIGIBLE = "SUBSCRIPTION_NOT_ELIGIBLE"
    NOT_APPLICABLE_FOR_STATE = "NOT_APPLICABLE_FOR_STATE"
    LEAD_NO_LONGER_CONFIGURED = "LEAD_NO_LONGER_CONFIGURED"
    REPLACED_BY_MORE_RECENT_LEAD = "REPLACED_BY_MORE_RECENT_LEAD"


_FLAG_ORDER = {member: index for index, member in enumerate(MonitoringFlag)}
_KIND_ORDER = {member: index for index, member in enumerate(ReminderKind)}


@dataclass(frozen=True)
class AlertCandidate:
    """A reminder that is due now. Contains no user-facing text (copy is localized in the app).

    ``notify_on`` is ``as_of`` in the preference time zone; converting it to an instant
    and applying quiet hours are the backend's job.
    """

    dedup_key: str
    subscription_id: str
    kind: ReminderKind
    target_date: date
    lead_days: int
    fire_on: date
    notify_on: date
    days_until: int
    is_catch_up: bool
    date_basis: DateBasis
    flags: tuple[MonitoringFlag, ...]
    evidence_refs: tuple[str, ...]


@dataclass(frozen=True)
class SupersededReminder:
    """A **queued** reminder the backend should cancel. Delivered reminders never appear here."""

    record: ReminderRecord
    dedup_key: str
    reason: SupersessionReason


@dataclass(frozen=True)
class MonitoringStatus:
    """Planning outcome for one subscription (one per input schedule)."""

    subscription_id: str
    state: SubscriptionState
    kind: ReminderKind
    outcome: PlanOutcome
    target_date: date | None
    date_basis: DateBasis
    flags: tuple[MonitoringFlag, ...]
    #: Earliest future fire date not already in history; None if there is none.
    next_check_on: date | None
    candidate_key: str | None
    #: Target dates in history after as_of that differ from the current one (date corrections).
    previous_target_dates: tuple[date, ...]
    #: The subset of previous_target_dates with a reminder already delivered (not recallable).
    delivered_for_previous_targets: tuple[date, ...]
    evidence_refs: tuple[str, ...]


@dataclass(frozen=True)
class MonitoringReport:
    engine_version: str
    user_ref: str
    as_of: date
    time_zone: str
    preference_version: str
    allow_estimated_dates: bool
    candidates: tuple[AlertCandidate, ...]
    statuses: tuple[MonitoringStatus, ...]
    superseded: tuple[SupersededReminder, ...]
    already_delivered_skipped: int
    already_queued_skipped: int

    def status(self, subscription_id: str) -> MonitoringStatus:
        for item in self.statuses:
            if item.subscription_id == subscription_id:
                return item
        raise KeyError(subscription_id)


def dedup_key(user_ref: str, subscription_id: str, kind: ReminderKind, target_date: date, lead_days: int) -> str:
    """Deterministic, user-scoped key. IDs cannot contain ``|``, so the key is unambiguous.

    Opaque by contract: store and compare it, never parse it.
    """
    return f"{ENGINE_VERSION}|{user_ref}|{subscription_id}|{kind.value}|{target_date.isoformat()}|{lead_days}"


# --- input checks -------------------------------------------------------------------------


def _subscription_refs(subscription_ids: Iterable[str]) -> tuple[RecordRef, ...]:
    return tuple(RecordRef(RecordKind.SUBSCRIPTION, subscription_id) for subscription_id in subscription_ids)


def _index_schedules(schedules: Iterable[SubscriptionSchedule]) -> dict[str, SubscriptionSchedule]:
    index: dict[str, SubscriptionSchedule] = {}
    conflicting: set[str] = set()
    for item in schedules:
        if not isinstance(item, SubscriptionSchedule):
            raise TypeError(f"schedules must be SubscriptionSchedule, got {type(item).__name__}.")
        existing = index.get(item.subscription_id)
        if existing is None:
            index[item.subscription_id] = item
        elif existing != item:
            conflicting.add(item.subscription_id)
    if conflicting:
        raise InvalidMonitoringError(
            f"Conflicting schedules for subscription {min(conflicting)!r}.",
            reason=ErrorReason.CONFLICTING_SCHEDULES,
            record_refs=_subscription_refs(conflicting),
        )
    return index


def _index_history(
    history: Iterable[ReminderRecord], schedules: dict[str, SubscriptionSchedule]
) -> dict[tuple[str, ReminderKind, date, int], ReminderRecord]:
    index: dict[tuple[str, ReminderKind, date, int], ReminderRecord] = {}
    conflicting: set[tuple[str, str, date, int]] = set()
    unknown: set[str] = set()
    for item in history:
        if not isinstance(item, ReminderRecord):
            raise TypeError(f"history must be ReminderRecord, got {type(item).__name__}.")
        if item.subscription_id not in schedules:
            unknown.add(item.subscription_id)
            continue
        existing = index.get(item.identity)
        if existing is None:
            index[item.identity] = item
        elif existing != item:
            conflicting.add((item.subscription_id, item.kind.value, item.target_date, item.lead_days))
    if unknown:
        raise InvalidMonitoringError(
            f"Reminder history refers to unknown subscription {min(unknown)!r}.",
            reason=ErrorReason.UNKNOWN_SUBSCRIPTION_IN_HISTORY,
            record_refs=_subscription_refs(unknown),
        )
    if conflicting:
        # Attributed to the subscription only: reminder dates and leads are never exposed.
        raise InvalidMonitoringError(
            f"Reminder history has conflicting statuses for {min(conflicting)}.",
            reason=ErrorReason.CONFLICTING_HISTORY,
            record_refs=_subscription_refs(subscription_id for subscription_id, *_ in conflicting),
        )
    return index


# --- planning --------------------------------------------------------------------------------


@dataclass
class _Plan:
    candidate: AlertCandidate | None
    status: MonitoringStatus
    superseded: list[SupersededReminder]
    delivered_skipped: int = 0
    queued_skipped: int = 0


def _ordered(flags: set[MonitoringFlag]) -> tuple[MonitoringFlag, ...]:
    return tuple(sorted(flags, key=_FLAG_ORDER.__getitem__))


def _plan(
    schedule: SubscriptionSchedule,
    records: list[ReminderRecord],
    preferences: AlertPreferences,
    as_of: date,
    user_ref: str,
) -> _Plan:
    state = schedule.state
    is_trial = state is SubscriptionState.TRIAL
    kind = ReminderKind.TRIAL_ENDING if is_trial else ReminderKind.RENEWAL_UPCOMING
    eligible = is_trial or state in _RENEWAL_STATES
    if is_trial:
        target, basis = schedule.trial_ends_on, schedule.trial_date_basis
    else:
        target, basis = schedule.next_renewal_on, schedule.renewal_date_basis
    if not eligible:
        target, basis = None, DateBasis.UNKNOWN  # dates of ineligible subscriptions are not used

    superseded: list[SupersededReminder] = []
    queued = [r for r in records if r.delivery_status is DeliveryStatus.QUEUED]

    def supersede(record: ReminderRecord, reason: SupersessionReason) -> None:
        # Invariant on every path: a delivered reminder cannot be recalled, so never supersede it.
        if record.delivery_status is not DeliveryStatus.QUEUED:
            return
        superseded.append(SupersededReminder(record, dedup_key(user_ref, *record.identity), reason))

    flags: set[MonitoringFlag] = set()
    if state is SubscriptionState.CANCELLATION_REQUESTED:
        flags.add(MonitoringFlag.CANCELLATION_UNCONFIRMED)
    if is_trial:
        flags.add(MonitoringFlag.TRIAL_CONVERSION_UNKNOWN)
        if schedule.next_renewal_on is not None:
            flags.add(MonitoringFlag.RENEWAL_DATE_NOT_USED_DURING_TRIAL)
    if target is not None:
        if basis is DateBasis.ESTIMATED:
            flags.add(MonitoringFlag.ESTIMATED_DATE)
        if schedule.billing_date_time_zone is None:
            flags.add(MonitoringFlag.BILLING_DATE_ZONE_UNKNOWN)
        elif schedule.billing_date_time_zone != preferences.time_zone:
            flags.add(MonitoringFlag.BILLING_DATE_ZONE_DIFFERS)

    # Reminders of the other kind no longer apply (e.g. trial reminders after conversion).
    # For an ineligible subscription, all queued reminders are withdrawn below instead.
    for record in queued:
        if eligible and record.kind is not kind:
            supersede(record, SupersessionReason.NOT_APPLICABLE_FOR_STATE)
    same_kind = [r for r in records if r.kind is kind]
    same_kind_queued = [r for r in same_kind if r.delivery_status is DeliveryStatus.QUEUED]

    def finish(outcome: PlanOutcome, **extra: object) -> _Plan:
        status = MonitoringStatus(
            subscription_id=schedule.subscription_id,
            state=state,
            kind=kind,
            outcome=outcome,
            target_date=target,
            date_basis=basis,
            flags=_ordered(flags),
            next_check_on=extra.get("next_check_on"),  # type: ignore[arg-type]
            candidate_key=extra.get("candidate_key"),  # type: ignore[arg-type]
            previous_target_dates=extra.get("previous", ()),  # type: ignore[arg-type]
            delivered_for_previous_targets=extra.get("delivered_previous", ()),  # type: ignore[arg-type]
            evidence_refs=schedule.evidence_refs,
        )
        return _Plan(extra.get("candidate"), status, superseded)  # type: ignore[arg-type]

    # Outcomes without a usable target: every queued reminder of this kind is withdrawn.
    blocking: tuple[PlanOutcome, SupersessionReason] | None = None
    if not eligible:
        blocking = (PlanOutcome.NOT_ELIGIBLE_STATE, SupersessionReason.SUBSCRIPTION_NOT_ELIGIBLE)
    elif target is None:
        blocking = (PlanOutcome.NO_DATE, SupersessionReason.DATE_NO_LONGER_KNOWN)
    elif basis is DateBasis.ESTIMATED and not preferences.allow_estimated_dates:
        blocking = (PlanOutcome.ESTIMATED_DATE_SUPPRESSED, SupersessionReason.ESTIMATED_DATE_SUPPRESSED)
    elif target < as_of:
        blocking = (PlanOutcome.TARGET_DATE_PASSED, SupersessionReason.TARGET_DATE_PASSED)
    if blocking is not None:
        for record in queued if not eligible else same_kind_queued:
            supersede(record, blocking[1])
        return finish(blocking[0])
    assert target is not None

    # Date corrections: history for another target strictly after as_of (see module docstring).
    previous = sorted({r.target_date for r in same_kind if r.target_date != target and r.target_date > as_of})
    delivered_previous = sorted(
        {
            r.target_date
            for r in same_kind
            if r.target_date in previous and r.delivery_status is DeliveryStatus.DELIVERED
        }
    )
    if previous:
        flags.add(MonitoringFlag.TARGET_DATE_CHANGED)
    if delivered_previous:
        flags.add(MonitoringFlag.PREVIOUS_REMINDER_ALREADY_DELIVERED)
    leads = preferences.lead_days_for(kind)
    for record in same_kind_queued:
        if record.target_date != target:
            if record.target_date > as_of:
                supersede(record, SupersessionReason.TARGET_DATE_CHANGED)
            elif record.target_date == as_of:
                supersede(record, SupersessionReason.OCCURRENCE_NO_LONGER_CURRENT)
            else:
                supersede(record, SupersessionReason.TARGET_DATE_PASSED)
        elif record.lead_days not in leads:
            supersede(record, SupersessionReason.LEAD_NO_LONGER_CONFIGURED)
    extra = {"previous": tuple(previous), "delivered_previous": tuple(delivered_previous)}

    if not leads:
        return finish(PlanOutcome.NO_LEAD_DAYS_CONFIGURED, **extra)

    history_for_target = {r.lead_days: r for r in same_kind if r.target_date == target}
    due = [lead for lead in leads if target - timedelta(days=lead) <= as_of]
    future_fire_dates = [
        target - timedelta(days=lead)
        for lead in leads
        if target - timedelta(days=lead) > as_of and lead not in history_for_target
    ]
    extra["next_check_on"] = min(future_fire_dates) if future_fire_dates else None

    if not due:
        return finish(PlanOutcome.SCHEDULED_LATER, **extra)

    chosen = min(due)  # most recent due lead
    older = [lead for lead in due if lead > chosen]
    for lead in older:
        record = history_for_target.get(lead)
        if record is not None and record.delivery_status is DeliveryStatus.QUEUED:
            supersede(record, SupersessionReason.REPLACED_BY_MORE_RECENT_LEAD)
    if any(lead not in history_for_target for lead in older):
        flags.add(MonitoringFlag.OLDER_LEADS_SKIPPED)

    existing = history_for_target.get(chosen)
    if existing is not None:
        plan = finish(
            PlanOutcome.ALREADY_DELIVERED
            if existing.delivery_status is DeliveryStatus.DELIVERED
            else PlanOutcome.ALREADY_QUEUED,
            **extra,
        )
        if existing.delivery_status is DeliveryStatus.DELIVERED:
            plan.delivered_skipped = 1
        else:
            plan.queued_skipped = 1
        return plan

    fire_on = target - timedelta(days=chosen)
    key = dedup_key(user_ref, schedule.subscription_id, kind, target, chosen)
    candidate_flags = set(flags)
    if fire_on < as_of:
        candidate_flags.add(MonitoringFlag.CATCH_UP)
    candidate = AlertCandidate(
        dedup_key=key,
        subscription_id=schedule.subscription_id,
        kind=kind,
        target_date=target,
        lead_days=chosen,
        fire_on=fire_on,
        notify_on=as_of,
        days_until=(target - as_of).days,
        is_catch_up=fire_on < as_of,
        date_basis=basis,
        flags=_ordered(candidate_flags),
        evidence_refs=schedule.evidence_refs,
    )
    return finish(PlanOutcome.CANDIDATE_DUE, candidate=candidate, candidate_key=key, **extra)


# --- entry point -------------------------------------------------------------------------------


def evaluate_monitoring(
    schedules: Iterable[SubscriptionSchedule],
    preferences: AlertPreferences,
    as_of: date,
    user_ref: str,
    history: Iterable[ReminderRecord] = (),
) -> MonitoringReport:
    """Plan the reminders due on ``as_of`` for one user.

    Args:
        schedules: backend-validated schedules, one per subscription. Identical
            repeats are tolerated; conflicting ones raise ``InvalidMonitoringError``.
        preferences: the user's explicit reminder settings and time zone.
        as_of: the evaluation date, as a local date in ``preferences.time_zone``,
            computed by the caller. The clock is never read.
        user_ref: opaque internal user reference used to scope deduplication keys
            (not an email address or other personal data).
        history: reminders already queued or delivered **for this user only**. The
            backend must scope it to the authenticated user; records carry no user field.
            Keys make reruns idempotent but do not guarantee exactly-once delivery under
            concurrent workers (see module docstring).

    Returns:
        A ``MonitoringReport``: at most one candidate per subscription, one status per
        subscription, and the queued reminders to cancel. Output is sorted and does not
        depend on input order.

    Raises:
        InvalidMonitoringError: invalid ``as_of`` or ``user_ref``, conflicting schedules,
            conflicting history, or history for a subscription not in ``schedules``.
        TypeError: wrong input types.
    """
    if not isinstance(preferences, AlertPreferences):
        raise TypeError("preferences must be AlertPreferences.")
    as_of = _day("as_of", as_of)
    if as_of < MIN_AS_OF:
        # A request-wide problem: no record is at fault, so there are no references.
        raise InvalidMonitoringError(f"as_of must be on or after {MIN_AS_OF}.", reason=ErrorReason.AS_OF_OUT_OF_RANGE)
    user_ref = _id("user_ref", user_ref)

    index = _index_schedules(schedules)
    history_index = _index_history(history, index)
    by_subscription: dict[str, list[ReminderRecord]] = {}
    for record in history_index.values():
        by_subscription.setdefault(record.subscription_id, []).append(record)

    candidates: list[AlertCandidate] = []
    statuses: list[MonitoringStatus] = []
    superseded: list[SupersededReminder] = []
    delivered_skipped = queued_skipped = 0
    for subscription_id in sorted(index):
        records = sorted(
            by_subscription.get(subscription_id, []),
            key=lambda r: (_KIND_ORDER[r.kind], r.target_date, r.lead_days),
        )
        plan = _plan(index[subscription_id], records, preferences, as_of, user_ref)
        if plan.candidate is not None:
            candidates.append(plan.candidate)
        statuses.append(plan.status)
        superseded.extend(plan.superseded)
        delivered_skipped += plan.delivered_skipped
        queued_skipped += plan.queued_skipped

    superseded.sort(key=lambda s: (s.record.subscription_id, _KIND_ORDER[s.record.kind], s.record.target_date, s.record.lead_days))
    return MonitoringReport(
        engine_version=ENGINE_VERSION,
        user_ref=user_ref,
        as_of=as_of,
        time_zone=preferences.time_zone,
        preference_version=preferences.preference_version,
        allow_estimated_dates=preferences.allow_estimated_dates,
        candidates=tuple(candidates),
        statuses=tuple(statuses),
        superseded=tuple(superseded),
        already_delivered_skipped=delivered_skipped,
        already_queued_skipped=queued_skipped,
    )
