"""Unit tests for the Monitoring Engine (Milestone 3).

All fixtures are synthetic (ARCHITECTURE.md §0 rule 9). Lead days are test settings,
not product defaults.
"""

from __future__ import annotations

import dataclasses
import random
from datetime import date, datetime, timedelta

import pytest

from fortis_ai.analyzers.monitoring import (
    ENGINE_VERSION,
    AlertCandidate,
    MonitoringFlag as F,
    MonitoringReport,
    MonitoringStatus,
    PlanOutcome as O,
    SupersededReminder,
    SupersessionReason as R,
    dedup_key,
    evaluate_monitoring,
)
from fortis_ai.schemas.monitoring import (
    MAX_LEAD_DAYS,
    MIN_AS_OF,
    AlertPreferences,
    DateBasis as B,
    DeliveryStatus as DS,
    InvalidMonitoringError,
    ReminderKind as K,
    ReminderRecord,
    SubscriptionSchedule,
    SubscriptionState as S,
)

TZ = "Africa/Casablanca"
USER = "user-001"
RENEWAL = date(2026, 12, 21)
TRIAL_END = date(2026, 12, 10)
PREFS = AlertPreferences("prefs-v1", TZ, renewal_lead_days=(7, 3, 1), trial_lead_days=(3, 1))


def dec(n: int) -> date:
    return date(2026, 12, n)


def sched(
    sub: str = "canva",
    state: S = S.CONFIRMED_BILLING,
    renewal: date | None = RENEWAL,
    basis: B = B.STATED_ON_EVIDENCE,
    trial: date | None = None,
    trial_basis: B = B.UNKNOWN,
    zone: str | None = TZ,
    evidence=("ev-001",),
) -> SubscriptionSchedule:
    return SubscriptionSchedule(
        sub, state, renewal, basis if renewal is not None else B.UNKNOWN, trial, trial_basis, zone, evidence
    )


def trial_sched(sub: str = "notion", end: date | None = TRIAL_END, basis: B = B.STATED_ON_EVIDENCE, **kw):
    return sched(sub, S.TRIAL, renewal=None, trial=end, trial_basis=basis if end is not None else B.UNKNOWN, **kw)


def rec(lead: int, status: DS = DS.DELIVERED, target: date = RENEWAL, sub: str = "canva", kind: K = K.RENEWAL_UPCOMING):
    return ReminderRecord(sub, kind, target, lead, status)


def run(schedules, as_of, history=(), prefs=PREFS) -> MonitoringReport:
    return evaluate_monitoring(schedules, prefs, as_of, USER, history)


def only(report: MonitoringReport) -> tuple[AlertCandidate | None, MonitoringStatus]:
    assert len(report.statuses) == 1
    return (report.candidates[0] if report.candidates else None), report.statuses[0]


# === input validation ======================================================================


class TestScheduleValidation:
    def test_valid_schedule_normalizes_strings_and_evidence(self):
        s = SubscriptionSchedule("canva", "LIKELY", "2026-12-21", "USER_PROVIDED", evidence_refs=["b", "a", "a"])  # type: ignore[arg-type]
        assert s.state is S.LIKELY and s.next_renewal_on == RENEWAL and s.evidence_refs == ("a", "b")

    @pytest.mark.parametrize("bad_id", ["", "a b", "a|b", "x" * 129, None, 3])
    def test_invalid_subscription_ids(self, bad_id):
        with pytest.raises(InvalidMonitoringError):
            sched(sub=bad_id)

    @pytest.mark.parametrize("bad_day", ["2026-02-30", "20261221", "2026-W52-1", "21/12/2026", 20261221])
    def test_invalid_dates(self, bad_day):
        with pytest.raises(InvalidMonitoringError):
            sched(renewal=bad_day)

    def test_datetime_rejected(self):
        with pytest.raises(InvalidMonitoringError, match="datetime"):
            sched(renewal=datetime(2026, 12, 21, 9, 0))  # type: ignore[arg-type]

    @pytest.mark.parametrize("bad_state", ["ACTIVE", "cancelled", "", None])
    def test_invalid_states(self, bad_state):
        with pytest.raises(InvalidMonitoringError):
            sched(state=bad_state)

    def test_date_and_basis_must_agree(self):
        with pytest.raises(InvalidMonitoringError, match="basis UNKNOWN"):
            SubscriptionSchedule("canva", S.LIKELY, RENEWAL, B.UNKNOWN)
        with pytest.raises(InvalidMonitoringError, match="must be UNKNOWN"):
            SubscriptionSchedule("canva", S.LIKELY, None, B.USER_PROVIDED)
        with pytest.raises(InvalidMonitoringError, match="trial_ends_on"):
            SubscriptionSchedule("canva", S.TRIAL, trial_ends_on=TRIAL_END, trial_date_basis=B.UNKNOWN)

    def test_stated_on_evidence_requires_evidence_refs(self):
        with pytest.raises(InvalidMonitoringError, match="evidence_refs"):
            sched(evidence=())
        assert sched(basis=B.USER_PROVIDED, evidence=()).evidence_refs == ()

    @pytest.mark.parametrize("bad_tz", ["+01:00", "CET", "africa/casablanca", "Africa//Casablanca", ""])
    def test_invalid_billing_time_zone(self, bad_tz):
        with pytest.raises(InvalidMonitoringError):
            sched(zone=bad_tz)

    def test_evidence_refs_must_be_collection_of_ids(self):
        with pytest.raises(InvalidMonitoringError):
            sched(evidence="ev-001")
        with pytest.raises(InvalidMonitoringError):
            sched(evidence=("ok", "not ok"))

    def test_frozen(self):
        with pytest.raises(dataclasses.FrozenInstanceError):
            sched().state = S.EXPIRED  # type: ignore[misc]


class TestPreferenceAndHistoryValidation:
    def test_leads_are_stored_longest_first(self):
        p = AlertPreferences("p", TZ, [1, 7, 3], [0])  # type: ignore[arg-type]
        assert p.renewal_lead_days == (7, 3, 1) and p.trial_lead_days == (0,)

    @pytest.mark.parametrize("bad", [(-1,), (MAX_LEAD_DAYS + 1,), (1.0,), (True,), ("3",), (3, 3), "7", 7, None])
    def test_invalid_lead_days(self, bad):
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("p", TZ, bad, ())  # type: ignore[arg-type]
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("p", TZ, (), bad)  # type: ignore[arg-type]

    def test_lead_boundaries_and_empty(self):
        assert AlertPreferences("p", TZ, (0, MAX_LEAD_DAYS), ()).renewal_lead_days == (MAX_LEAD_DAYS, 0)

    @pytest.mark.parametrize("bad", [1, 0, None, "false"])
    def test_allow_estimated_must_be_bool(self, bad):
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("p", TZ, (), (), bad)  # type: ignore[arg-type]

    def test_allow_estimated_defaults_to_false(self):
        assert AlertPreferences("p", TZ, (), ()).allow_estimated_dates is False

    def test_invalid_preference_zone_and_version(self):
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("p", "GMT", (), ())
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("", TZ, (), ())

    @pytest.mark.parametrize("zone", ["Foo/Bar", "AFRICA/CASABLANCA", "Africa/casablanca"])
    def test_zone_must_be_an_exact_tzdata_name(self, zone):
        # Formerly accepted (format-only validation); rejected since the review corrections.
        with pytest.raises(InvalidMonitoringError):
            AlertPreferences("p", zone, (), ())

    @pytest.mark.parametrize(
        "kwargs",
        [
            {"kind": "SOON"},
            {"target_date": "2026-13-01"},
            {"lead_days": -1},
            {"lead_days": 61},
            {"lead_days": True},
            {"delivery_status": "SENT"},
            {"subscription_id": "a b"},
        ],
    )
    def test_invalid_reminder_records(self, kwargs):
        base = {"subscription_id": "canva", "kind": K.RENEWAL_UPCOMING, "target_date": RENEWAL, "lead_days": 7, "delivery_status": DS.QUEUED}
        with pytest.raises(InvalidMonitoringError):
            ReminderRecord(**{**base, **kwargs})


class TestEvaluateValidation:
    def test_as_of_must_be_a_date(self):
        with pytest.raises(InvalidMonitoringError):
            run([sched()], datetime(2026, 12, 14, 8, 0))
        with pytest.raises(InvalidMonitoringError):
            run([sched()], "2026-12-32")
        assert run([sched()], "2026-12-14").as_of == dec(14)

    def test_as_of_lower_limit(self):
        with pytest.raises(InvalidMonitoringError):
            run([], MIN_AS_OF - timedelta(days=1))
        assert run([], MIN_AS_OF).as_of == MIN_AS_OF

    @pytest.mark.parametrize("bad_user", ["", "a|b", "user 1", None])
    def test_user_ref_validated(self, bad_user):
        with pytest.raises(InvalidMonitoringError):
            evaluate_monitoring([], PREFS, dec(14), bad_user)

    def test_identical_duplicate_schedules_tolerated_conflicting_rejected(self):
        assert len(run([sched(), sched()], dec(14)).statuses) == 1
        with pytest.raises(InvalidMonitoringError, match="Conflicting schedules"):
            run([sched(), sched(renewal=dec(22))], dec(14))

    def test_conflicting_schedule_error_is_order_independent(self):
        items = [sched("b"), sched("b", renewal=dec(22)), sched("a"), sched("a", renewal=dec(23))]
        messages = set()
        rng = random.Random(1)
        for _ in range(10):
            rng.shuffle(items)
            with pytest.raises(InvalidMonitoringError) as info:
                run(items, dec(14))
            messages.add(str(info.value))
        assert messages == {"Conflicting schedules for subscription 'a'."}

    def test_history_for_unknown_subscription_rejected(self):
        with pytest.raises(InvalidMonitoringError, match="unknown subscription"):
            run([sched()], dec(14), [rec(7, sub="netflix")])

    def test_conflicting_history_rejected_identical_tolerated(self):
        assert run([sched()], dec(14), [rec(7), rec(7)]).statuses[0].outcome is O.ALREADY_DELIVERED
        with pytest.raises(InvalidMonitoringError, match="conflicting statuses"):
            run([sched()], dec(14), [rec(7, DS.DELIVERED), rec(7, DS.QUEUED)])

    def test_wrong_types(self):
        with pytest.raises(TypeError):
            run([{"subscription_id": "canva"}], dec(14))  # type: ignore[list-item]
        with pytest.raises(TypeError):
            run([sched()], dec(14), [("canva", 7)])  # type: ignore[list-item]
        with pytest.raises(TypeError):
            evaluate_monitoring([sched()], {"time_zone": TZ}, dec(14), USER)  # type: ignore[arg-type]


# === 7-, 3- and 1-day leads ================================================================


@pytest.mark.parametrize(
    ("as_of", "outcome", "lead", "catch_up", "next_check"),
    [
        (dec(13), O.SCHEDULED_LATER, None, None, dec(14)),
        (dec(14), O.CANDIDATE_DUE, 7, False, dec(18)),
        (dec(15), O.CANDIDATE_DUE, 7, True, dec(18)),
        (dec(18), O.CANDIDATE_DUE, 3, False, dec(20)),
        (dec(19), O.CANDIDATE_DUE, 3, True, dec(20)),
        (dec(20), O.CANDIDATE_DUE, 1, False, None),
        (dec(21), O.CANDIDATE_DUE, 1, True, None),
        (dec(22), O.TARGET_DATE_PASSED, None, None, None),
    ],
)
def test_lead_schedule_without_history(as_of, outcome, lead, catch_up, next_check):
    candidate, status = only(run([sched()], as_of))
    assert status.outcome is outcome
    assert status.next_check_on == next_check
    if lead is None:
        assert candidate is None and status.candidate_key is None
    else:
        assert candidate is not None
        assert candidate.lead_days == lead and candidate.is_catch_up is catch_up
        assert candidate.fire_on == RENEWAL - timedelta(days=lead)
        assert candidate.notify_on == as_of
        assert candidate.days_until == (RENEWAL - as_of).days
        assert (F.CATCH_UP in candidate.flags) is catch_up
        assert status.candidate_key == candidate.dedup_key


def test_late_run_produces_one_catch_up_for_most_recent_due_lead():
    # Dec 19: leads 7 (Dec 14) and 3 (Dec 18) are both due; only 3 is produced.
    report = run([sched()], dec(19))
    candidate, status = only(report)
    assert len(report.candidates) == 1
    assert candidate.lead_days == 3 and candidate.is_catch_up
    assert F.OLDER_LEADS_SKIPPED in candidate.flags and F.OLDER_LEADS_SKIPPED in status.flags
    assert status.next_check_on == dec(20)  # lead 1 is preserved


def test_very_late_run_on_the_day_still_one_candidate():
    report = run([sched()], RENEWAL)
    assert [c.lead_days for c in report.candidates] == [1]
    assert report.candidates[0].days_until == 0


def test_lead_zero_fires_on_the_day_without_catch_up():
    prefs = AlertPreferences("p", TZ, (3, 0), ())
    candidate, _ = only(run([sched()], RENEWAL, prefs=prefs))
    assert candidate.lead_days == 0 and not candidate.is_catch_up


def test_older_leads_not_flagged_as_skipped_when_already_delivered():
    candidate, status = only(run([sched()], dec(18), [rec(7)]))
    assert candidate.lead_days == 3
    assert F.OLDER_LEADS_SKIPPED not in candidate.flags


def test_daily_runs_with_feedback_send_each_lead_exactly_once():
    history: list[ReminderRecord] = []
    sent = []
    day = dec(1)
    while day <= dec(23):
        report = run([sched()], day, history)
        for c in report.candidates:
            sent.append((day, c.lead_days))
            history.append(rec(c.lead_days))
        day += timedelta(days=1)
    assert sent == [(dec(14), 7), (dec(18), 3), (dec(20), 1)]


def test_sparse_runs_send_one_catch_up_and_keep_later_leads():
    history: list[ReminderRecord] = []
    sent = []
    for day in [dec(10), dec(19), dec(20), dec(22)]:
        for c in run([sched()], day, history).candidates:
            sent.append((day, c.lead_days, c.is_catch_up))
            history.append(rec(c.lead_days))
    assert sent == [(dec(19), 3, True), (dec(20), 1, False)]


def test_repeated_run_without_history_is_identical_and_same_key():
    first = run([sched()], dec(14))
    second = run([sched()], dec(14))
    assert first == second
    assert first.candidates[0].dedup_key == second.candidates[0].dedup_key


def test_repeated_run_with_delivered_history_has_no_repeat():
    report = run([sched()], dec(14), [rec(7)])
    candidate, status = only(report)
    assert candidate is None and status.outcome is O.ALREADY_DELIVERED
    assert report.already_delivered_skipped == 1 and status.next_check_on == dec(18)


def test_repeated_run_with_queued_history_has_no_repeat():
    report = run([sched()], dec(15), [rec(7, DS.QUEUED)])
    _, status = only(report)
    assert status.outcome is O.ALREADY_QUEUED and report.already_queued_skipped == 1
    assert report.superseded == ()


def test_queued_older_lead_is_superseded_by_more_recent_due_lead():
    report = run([sched()], dec(19), [rec(7, DS.QUEUED)])
    candidate, _ = only(report)
    assert candidate.lead_days == 3
    assert [(s.record.lead_days, s.reason) for s in report.superseded] == [(7, R.REPLACED_BY_MORE_RECENT_LEAD)]


def test_future_lead_already_queued_is_not_a_next_check():
    _, status = only(run([sched()], dec(14), [rec(7), rec(3, DS.QUEUED)]))
    assert status.next_check_on == dec(20)


# === deduplication keys =====================================================================


def test_dedup_key_is_user_scoped_and_structured():
    key = run([sched()], dec(14)).candidates[0].dedup_key
    assert key == dedup_key(USER, "canva", K.RENEWAL_UPCOMING, RENEWAL, 7)
    assert key == f"{ENGINE_VERSION}|{USER}|canva|RENEWAL_UPCOMING|2026-12-21|7"
    other_user = evaluate_monitoring([sched()], PREFS, dec(14), "user-002").candidates[0].dedup_key
    assert other_user != key


def test_dedup_key_differs_by_target_lead_and_kind():
    keys = {
        dedup_key(USER, "canva", K.RENEWAL_UPCOMING, RENEWAL, 7),
        dedup_key(USER, "canva", K.RENEWAL_UPCOMING, RENEWAL, 3),
        dedup_key(USER, "canva", K.RENEWAL_UPCOMING, dec(22), 7),
        dedup_key(USER, "canva", K.TRIAL_ENDING, RENEWAL, 7),
    }
    assert len(keys) == 4


def test_history_matching_is_structured_not_key_parsing():
    # History for the same user identity matches by fields; a record for a different lead does not.
    _, status = only(run([sched()], dec(14), [rec(3)]))
    assert status.outcome is O.CANDIDATE_DUE


# === changed dates ==========================================================================


def test_date_moved_later_supersedes_queued_and_alerts_for_new_date():
    # Evaluated on Dec 20, while the old target (Dec 21) is still upcoming: a correction.
    new_date = dec(27)
    report = run([sched(renewal=new_date)], dec(20), [rec(7, DS.DELIVERED), rec(1, DS.QUEUED)])
    candidate, status = only(report)
    assert candidate.target_date == new_date and candidate.lead_days == 7  # Dec 20 = Dec 27 - 7
    assert [(s.record.lead_days, s.reason) for s in report.superseded] == [(1, R.TARGET_DATE_CHANGED)]
    assert status.previous_target_dates == (RENEWAL,)
    assert status.delivered_for_previous_targets == (RENEWAL,)
    assert {F.TARGET_DATE_CHANGED, F.PREVIOUS_REMINDER_ALREADY_DELIVERED} <= set(status.flags)


def test_delivered_reminders_are_never_superseded():
    report = run([sched(renewal=dec(28))], dec(15), [rec(7, DS.DELIVERED)])
    assert report.superseded == ()
    assert report.statuses[0].delivered_for_previous_targets == (RENEWAL,)


def test_date_moved_earlier_gives_catch_up_for_new_date():
    report = run([sched(renewal=dec(17))], dec(15), [rec(7, DS.QUEUED, target=RENEWAL)])
    candidate, status = only(report)
    assert candidate.target_date == dec(17) and candidate.lead_days == 3 and candidate.is_catch_up
    assert report.superseded[0].reason is R.TARGET_DATE_CHANGED


def test_previous_cycle_history_is_not_a_date_change():
    last_cycle = date(2026, 11, 21)
    report = run([sched()], dec(14), [rec(7, target=last_cycle), rec(1, DS.QUEUED, target=last_cycle)])
    candidate, status = only(report)
    assert candidate.lead_days == 7
    assert status.previous_target_dates == () and F.TARGET_DATE_CHANGED not in status.flags
    assert [s.reason for s in report.superseded] == [R.TARGET_DATE_PASSED]  # stale queued item for a past date


def test_lead_removed_from_preferences_supersedes_queued():
    prefs = AlertPreferences("prefs-v2", TZ, (3,), ())
    report = run([sched()], dec(14), [rec(7, DS.QUEUED)], prefs=prefs)
    assert [(s.record.lead_days, s.reason) for s in report.superseded] == [(7, R.LEAD_NO_LONGER_CONFIGURED)]
    assert report.statuses[0].outcome is O.SCHEDULED_LATER and report.statuses[0].next_check_on == dec(18)


def test_superseded_carries_the_derived_key():
    report = run([sched(renewal=dec(28))], dec(15), [rec(7, DS.QUEUED)])
    assert report.superseded[0].dedup_key == dedup_key(USER, "canva", K.RENEWAL_UPCOMING, RENEWAL, 7)


# === estimated and unknown dates =============================================================


def test_estimated_dates_suppressed_by_default():
    report = run([sched(basis=B.ESTIMATED, evidence=())], dec(14), [rec(7, DS.QUEUED)])
    candidate, status = only(report)
    assert candidate is None
    assert status.outcome is O.ESTIMATED_DATE_SUPPRESSED
    assert status.date_basis is B.ESTIMATED and F.ESTIMATED_DATE in status.flags
    assert [s.reason for s in report.superseded] == [R.ESTIMATED_DATE_SUPPRESSED]


def test_estimated_dates_allowed_only_explicitly_and_stay_labelled_estimated():
    prefs = AlertPreferences("p", TZ, (7, 3, 1), (3, 1), allow_estimated_dates=True)
    candidate, status = only(run([sched(state=S.LIKELY, basis=B.ESTIMATED, evidence=())], dec(14), prefs=prefs))
    assert candidate is not None and candidate.date_basis is B.ESTIMATED
    assert F.ESTIMATED_DATE in candidate.flags
    assert run([], dec(14), prefs=prefs).allow_estimated_dates is True


def test_no_output_ever_describes_an_estimate_as_stated():
    prefs = AlertPreferences("p", TZ, (7,), (3,), allow_estimated_dates=True)
    report = run([sched(basis=B.ESTIMATED, evidence=()), trial_sched(basis=B.ESTIMATED, evidence=())], dec(14), prefs=prefs)
    for item in [*report.candidates, *report.statuses]:
        assert item.date_basis is B.ESTIMATED and F.ESTIMATED_DATE in item.flags


def test_unknown_renewal_date_never_alerts():
    report = run([sched(renewal=None, evidence=())], dec(14), [rec(7, DS.QUEUED)])
    candidate, status = only(report)
    assert candidate is None and status.outcome is O.NO_DATE and status.target_date is None
    assert status.next_check_on is None
    assert [s.reason for s in report.superseded] == [R.DATE_NO_LONGER_KNOWN]


def test_target_in_the_past_is_not_reported_as_renewed():
    report = run([sched(renewal=dec(10))], dec(14), [rec(1, DS.QUEUED, target=dec(10))])
    candidate, status = only(report)
    assert candidate is None and status.outcome is O.TARGET_DATE_PASSED
    assert [s.reason for s in report.superseded] == [R.TARGET_DATE_PASSED]


def test_no_lead_days_configured():
    prefs = AlertPreferences("p", TZ, (), (3,))
    report = run([sched()], dec(14), [rec(7, DS.QUEUED)], prefs=prefs)
    assert report.statuses[0].outcome is O.NO_LEAD_DAYS_CONFIGURED and report.candidates == ()
    assert [s.reason for s in report.superseded] == [R.LEAD_NO_LONGER_CONFIGURED]


# === subscription states =====================================================================


def test_trial_produces_trial_ending_not_renewal():
    report = run([trial_sched()], dec(7))
    candidate, status = only(report)
    assert candidate.kind is K.TRIAL_ENDING and status.kind is K.TRIAL_ENDING
    assert candidate.target_date == TRIAL_END and candidate.lead_days == 3
    assert F.TRIAL_CONVERSION_UNKNOWN in candidate.flags


def test_trial_ignores_renewal_date_and_flags_it():
    s = SubscriptionSchedule("notion", S.TRIAL, dec(12), B.STATED_ON_EVIDENCE, TRIAL_END, B.STATED_ON_EVIDENCE, TZ, ("ev-9",))
    candidate, status = only(run([s], dec(9)))
    assert candidate.kind is K.TRIAL_ENDING and candidate.target_date == TRIAL_END
    assert F.RENEWAL_DATE_NOT_USED_DURING_TRIAL in status.flags


def test_trial_without_end_date_never_alerts():
    _, status = only(run([trial_sched(end=None, evidence=())], dec(7)))
    assert status.outcome is O.NO_DATE and status.kind is K.TRIAL_ENDING


def test_trial_converted_supersedes_queued_trial_reminders():
    report = run([sched("notion")], dec(14), [rec(1, DS.QUEUED, target=TRIAL_END, sub="notion", kind=K.TRIAL_ENDING)])
    assert [s.reason for s in report.superseded] == [R.NOT_APPLICABLE_FOR_STATE]


@pytest.mark.parametrize("state", [S.CANCELLED_CONFIRMED, S.EXPIRED, S.PAUSED, S.PAYMENT_FAILED, S.POSSIBLE, S.UNKNOWN])
def test_ineligible_states_produce_no_reminders(state):
    history = [rec(7, DS.QUEUED), rec(1, DS.QUEUED, target=TRIAL_END, kind=K.TRIAL_ENDING)]
    report = run([sched(state=state)], dec(14), history)
    candidate, status = only(report)
    assert candidate is None and status.outcome is O.NOT_ELIGIBLE_STATE
    assert status.target_date is None and status.next_check_on is None
    assert {s.reason for s in report.superseded} == {R.SUBSCRIPTION_NOT_ELIGIBLE}
    assert len(report.superseded) == 2


def test_cancellation_requested_is_flagged_uncertain():
    candidate, status = only(run([sched(state=S.CANCELLATION_REQUESTED)], dec(14)))
    assert candidate is not None and F.CANCELLATION_UNCONFIRMED in candidate.flags
    assert F.CANCELLATION_UNCONFIRMED in status.flags


@pytest.mark.parametrize("basis", [B.STATED_ON_EVIDENCE, B.USER_PROVIDED])
def test_likely_with_stated_or_user_date_alerts(basis):
    candidate, _ = only(run([sched(state=S.LIKELY, basis=basis)], dec(14)))
    assert candidate is not None and candidate.date_basis is basis


def test_likely_with_estimated_date_suppressed_by_default():
    _, status = only(run([sched(state=S.LIKELY, basis=B.ESTIMATED, evidence=())], dec(14)))
    assert status.outcome is O.ESTIMATED_DATE_SUPPRESSED


def test_likely_without_date_never_alerts():
    _, status = only(run([sched(state=S.LIKELY, renewal=None, evidence=())], dec(14)))
    assert status.outcome is O.NO_DATE


# === time zones =============================================================================


def test_billing_zone_unknown_is_flagged():
    candidate, _ = only(run([sched(zone=None)], dec(14)))
    assert F.BILLING_DATE_ZONE_UNKNOWN in candidate.flags


def test_billing_zone_differs_is_flagged_and_dates_not_shifted():
    candidate, _ = only(run([sched(zone="America/New_York")], dec(14)))
    assert F.BILLING_DATE_ZONE_DIFFERS in candidate.flags
    assert candidate.target_date == RENEWAL and candidate.fire_on == dec(14)  # no conversion


def test_matching_billing_zone_has_no_zone_flag():
    candidate, _ = only(run([sched()], dec(14)))
    assert not {F.BILLING_DATE_ZONE_UNKNOWN, F.BILLING_DATE_ZONE_DIFFERS} & set(candidate.flags)


def test_zone_names_compared_exactly():
    # A real zone with the same offset as Africa/Casablanca is still a different name.
    candidate, _ = only(run([sched(zone="Africa/El_Aaiun")], dec(14)))
    assert F.BILLING_DATE_ZONE_DIFFERS in candidate.flags


def test_report_carries_the_preference_zone():
    assert run([sched()], dec(14)).time_zone == TZ


def test_month_and_year_boundaries_use_calendar_arithmetic():
    s = sched(renewal=date(2027, 1, 2))
    candidate, status = only(run([s], date(2026, 12, 26)))
    assert candidate.lead_days == 7 and candidate.fire_on == date(2026, 12, 26)
    assert status.next_check_on == date(2026, 12, 30)


def test_leap_day_target():
    candidate, _ = only(run([sched(renewal=date(2028, 2, 29))], date(2028, 2, 26)))
    assert candidate.lead_days == 3 and candidate.fire_on == date(2028, 2, 26)


# === multiple subscriptions, ordering, determinism ===========================================


def _portfolio():
    schedules = [
        sched("spotify", renewal=dec(18)),
        sched("canva"),
        trial_sched("notion"),
        sched("adobe", renewal=None, evidence=()),
        sched("netflix", state=S.CANCELLED_CONFIRMED),
        sched("figma", state=S.CANCELLATION_REQUESTED, renewal=dec(15), zone=None),
    ]
    history = [rec(7, sub="spotify", target=dec(18)), rec(3, DS.QUEUED, sub="netflix")]
    return schedules, history


def test_portfolio_outcomes_and_sorting():
    schedules, history = _portfolio()
    report = run(schedules, dec(14), history)
    assert [s.subscription_id for s in report.statuses] == ["adobe", "canva", "figma", "netflix", "notion", "spotify"]
    assert [c.subscription_id for c in report.candidates] == sorted(c.subscription_id for c in report.candidates)
    outcomes = {s.subscription_id: s.outcome for s in report.statuses}
    assert outcomes == {
        "adobe": O.NO_DATE,
        "canva": O.CANDIDATE_DUE,
        "figma": O.CANDIDATE_DUE,
        "netflix": O.NOT_ELIGIBLE_STATE,
        "notion": O.TARGET_DATE_PASSED,
        "spotify": O.ALREADY_DELIVERED,  # its only due lead (7, Dec 11) was delivered; lead 3 fires Dec 15
    }
    assert {c.subscription_id: c.lead_days for c in report.candidates} == {"canva": 7, "figma": 1}
    assert report.status("spotify").next_check_on == dec(15)
    assert [s.record.subscription_id for s in report.superseded] == ["netflix"]


def test_at_most_one_candidate_per_subscription():
    schedules, history = _portfolio()
    for day in range(1, 24):
        ids = [c.subscription_id for c in run(schedules, dec(day), history).candidates]
        assert len(ids) == len(set(ids))


def test_output_independent_of_input_order():
    schedules, history = _portfolio()
    history = history + [rec(1, DS.QUEUED, sub="canva", target=dec(28)), rec(3, DS.DELIVERED, sub="canva", target=dec(28))]
    expected = run(schedules, dec(19), history)
    rng = random.Random(11)
    for _ in range(25):
        s, h = schedules[:], history[:]
        rng.shuffle(s)
        rng.shuffle(h)
        assert run(s + s[:2], dec(19), h + h[:1]) == expected


def test_evidence_refs_and_version_are_traceable():
    report = run([sched(evidence=("ev-2", "ev-1"))], dec(14))
    assert report.engine_version == ENGINE_VERSION == "monitoring-v1"
    assert report.preference_version == "prefs-v1" and report.user_ref == USER
    assert report.candidates[0].evidence_refs == ("ev-1", "ev-2")
    assert report.statuses[0].evidence_refs == ("ev-1", "ev-2")


def test_results_are_frozen_and_hashable():
    schedules, history = _portfolio()
    report = run(schedules, dec(14), history)
    hash(report)
    for obj in (report, report.candidates[0], report.statuses[0], report.superseded[0]):
        with pytest.raises(dataclasses.FrozenInstanceError):
            setattr(obj, dataclasses.fields(obj)[0].name, None)


def test_no_output_claims_charge_cancellation_or_renewal_success():
    forbidden = ("charged", "paid", "payment", "cancelled", "renewed", "confirmed", "recall", "success")
    for cls in (AlertCandidate, MonitoringStatus, MonitoringReport, SupersededReminder):
        for f in dataclasses.fields(cls):
            assert not any(w in f.name.lower() for w in forbidden), (cls.__name__, f.name)
    for enum in (O, F, R):
        for member in enum:
            # Negated caveats such as CANCELLATION_UNCONFIRMED are allowed: they say the opposite.
            value = member.value.lower().replace("unconfirmed", "")
            assert not any(w in value for w in forbidden), member


def test_report_status_lookup():
    report = run([sched()], dec(14))
    assert report.status("canva").outcome is O.CANDIDATE_DUE
    with pytest.raises(KeyError):
        report.status("adobe")


# --- delivered reminders are never superseded, on any path (found by mutation review) ------


@pytest.mark.parametrize("state", [S.CANCELLED_CONFIRMED, S.EXPIRED, S.PAUSED])
def test_delivered_history_of_ineligible_subscription_is_not_superseded(state):
    history = [rec(7, DS.DELIVERED), rec(1, DS.DELIVERED, target=TRIAL_END, kind=K.TRIAL_ENDING), rec(3, DS.QUEUED)]
    report = run([sched(state=state)], dec(14), history)
    assert [(s.record.lead_days, s.record.delivery_status) for s in report.superseded] == [(3, DS.QUEUED)]


def test_delivered_trial_reminder_after_conversion_is_not_superseded():
    history = [
        rec(3, DS.DELIVERED, target=TRIAL_END, sub="notion", kind=K.TRIAL_ENDING),
        rec(1, DS.QUEUED, target=TRIAL_END, sub="notion", kind=K.TRIAL_ENDING),
    ]
    report = run([sched("notion")], dec(9), history)
    assert [(s.record.lead_days, s.reason) for s in report.superseded] == [(1, R.NOT_APPLICABLE_FOR_STATE)]


@pytest.mark.parametrize(
    "schedule",
    [
        sched(renewal=None, evidence=()),  # date unknown
        sched(basis=B.ESTIMATED, evidence=()),  # estimated, suppressed
        sched(renewal=dec(10)),  # target passed
        sched(renewal=dec(28)),  # date changed
    ],
)
def test_no_path_supersedes_a_delivered_reminder(schedule):
    history = [rec(lead, DS.DELIVERED) for lead in (7, 3, 1)] + [rec(1, DS.DELIVERED, target=dec(10))]
    report = run([schedule], dec(14), history)
    assert report.superseded == ()


# === Final verification (Milestone 3 review) =================================================


# --- calendar limits: no OverflowError -------------------------------------------------------


def test_regression_dates_at_calendar_minimum_do_not_overflow():
    # Every subtraction (target - lead) runs only when target >= as_of >= MIN_AS_OF and
    # lead <= MAX_LEAD_DAYS, so the smallest possible fire date is exactly date.min.
    prefs = AlertPreferences("p", "UTC", (MAX_LEAD_DAYS, 0), (MAX_LEAD_DAYS,))
    candidate, status = only(run([sched(renewal=MIN_AS_OF, zone="UTC")], MIN_AS_OF, prefs=prefs))
    assert candidate.lead_days == 0 and status.outcome is O.CANDIDATE_DUE
    candidate, _ = only(run([sched(renewal=MIN_AS_OF + timedelta(days=MAX_LEAD_DAYS), zone="UTC")], MIN_AS_OF, prefs=prefs))
    assert candidate.lead_days == MAX_LEAD_DAYS and candidate.fire_on == MIN_AS_OF
    # A target at date.min is accepted as input and is simply in the past.
    history = [rec(MAX_LEAD_DAYS, DS.QUEUED, target=date.min), rec(0, DS.DELIVERED, target=date.min)]
    report = run([sched(renewal=date.min, zone="UTC")], MIN_AS_OF, history, prefs=prefs)
    assert report.statuses[0].outcome is O.TARGET_DATE_PASSED
    assert [s.reason for s in report.superseded] == [R.TARGET_DATE_PASSED]
    # Trial end at the minimum, and fire dates reaching date.min exactly.
    trial = trial_sched(end=MIN_AS_OF, zone="UTC")
    assert run([trial], MIN_AS_OF, prefs=prefs).candidates[0].fire_on == date.min


def test_dates_at_calendar_maximum_do_not_overflow():
    late = date.max
    report = run([sched(renewal=late, zone="UTC")], late - timedelta(days=1), [rec(7, DS.QUEUED, target=late)])
    assert report.statuses[0].outcome is O.CANDIDATE_DUE and report.candidates[0].days_until == 1
    assert run([sched(renewal=late)], late).candidates[0].days_until == 0


# --- multiple occurrences in history ----------------------------------------------------------


def test_billing_cycle_rolled_on_renewal_day_is_not_a_correction():
    # Dec 21 renewal receipt arrives on Dec 21; the backend sets the next date to Jan 21.
    next_cycle = date(2027, 1, 21)
    history = [rec(7), rec(3), rec(1, DS.QUEUED)]  # reminders for the Dec 21 occurrence
    report = run([sched(renewal=next_cycle)], dec(21), history)
    _, status = only(report)
    assert status.previous_target_dates == () and status.delivered_for_previous_targets == ()
    assert F.TARGET_DATE_CHANGED not in status.flags
    assert F.PREVIOUS_REMINDER_ALREADY_DELIVERED not in status.flags
    # The queued same-day reminder is withdrawn with a neutral reason, not "changed".
    assert [(s.record.lead_days, s.reason) for s in report.superseded] == [(1, R.OCCURRENCE_NO_LONGER_CURRENT)]


def test_many_prior_cycles_in_history_are_not_corrections():
    history = [rec(lead, target=date(2026, month, 21)) for month in range(1, 12) for lead in (7, 3, 1)]
    candidate, status = only(run([sched()], dec(14), history))
    assert candidate.lead_days == 7  # current occurrence still reminds
    assert status.previous_target_dates == () and F.TARGET_DATE_CHANGED not in status.flags


def test_prior_cycles_and_a_real_correction_are_told_apart():
    history = [
        rec(7, target=date(2026, 11, 21)),  # previous cycle (past)
        rec(1, DS.QUEUED, target=date(2026, 11, 21)),  # stale leftover from the previous cycle
        rec(7, DS.DELIVERED, target=dec(21)),  # upcoming date that was corrected
        rec(3, DS.QUEUED, target=dec(21)),
    ]
    report = run([sched(renewal=dec(24))], dec(18), history)
    _, status = only(report)
    assert status.previous_target_dates == (dec(21),)
    assert status.delivered_for_previous_targets == (dec(21),)
    assert {(s.record.target_date, s.reason) for s in report.superseded} == {
        (date(2026, 11, 21), R.TARGET_DATE_PASSED),
        (dec(21), R.TARGET_DATE_CHANGED),
    }


def test_two_successive_corrections_are_both_reported():
    history = [rec(7, target=dec(21)), rec(7, DS.QUEUED, target=dec(24))]
    report = run([sched(renewal=dec(28))], dec(16), history)
    assert report.statuses[0].previous_target_dates == (dec(21), dec(24))
    assert report.statuses[0].delivered_for_previous_targets == (dec(21),)
    assert [s.reason for s in report.superseded] == [R.TARGET_DATE_CHANGED]


# --- user scoping -----------------------------------------------------------------------------


def test_history_is_trusted_as_this_users_history():
    # Documented contract: records carry no user field, so the backend must scope them.
    # The same record suppresses the reminder whatever user_ref is passed.
    for user in ("user-001", "user-002"):
        report = evaluate_monitoring([sched()], PREFS, dec(14), user, [rec(7)])
        assert report.statuses[0].outcome is O.ALREADY_DELIVERED and report.user_ref == user


def test_concurrent_evaluations_yield_the_same_key():
    # Two workers with the same inputs produce identical candidates and keys; uniqueness
    # (e.g. a unique constraint on the key) must be enforced by the backend.
    a = run([sched()], dec(14))
    b = run([sched()], dec(14))
    assert a.candidates[0].dedup_key == b.candidates[0].dedup_key


# --- no delivered reminder is ever superseded (exhaustive) -------------------------------------


def test_no_delivered_reminder_is_superseded_on_any_path():
    rng = random.Random(2026)
    targets = [dec(n) for n in (1, 10, 14, 15, 18, 21, 28)] + [date(2027, 1, 21)]
    leads = (0, 1, 3, 7, 10)
    prefs_options = [
        PREFS,
        AlertPreferences("p2", TZ, (), (), allow_estimated_dates=True),
        AlertPreferences("p3", TZ, (10, 0), (7,), allow_estimated_dates=True),
    ]
    checked = 0
    for state in S:
        for basis in (B.STATED_ON_EVIDENCE, B.USER_PROVIDED, B.ESTIMATED, B.UNKNOWN):
            for _ in range(15):
                renewal = None if basis is B.UNKNOWN else rng.choice(targets)
                trial = None if basis is B.UNKNOWN else rng.choice(targets)
                s = SubscriptionSchedule("canva", state, renewal, basis, trial, basis, rng.choice([TZ, None]), ("ev-1",))
                identities = {(rng.choice(list(K)), rng.choice(targets), rng.choice(leads)) for _ in range(8)}
                history = [ReminderRecord("canva", k, t, lead, rng.choice(list(DS))) for k, t, lead in identities]
                for prefs in prefs_options:
                    report = run([s], dec(14), history, prefs=prefs)
                    assert all(x.record.delivery_status is DS.QUEUED for x in report.superseded)
                    delivered = {r.identity for r in history if r.delivery_status is DS.DELIVERED}
                    assert not delivered & {x.record.identity for x in report.superseded}
                    checked += 1
    assert checked == len(S) * 4 * 15 * len(prefs_options)


# === review corrections: structured error details =========================================

from fortis_ai.schemas.errors import ErrorReason as Why, RecordKind, RecordRef  # noqa: E402


def subs(*ids: str) -> tuple[RecordRef, ...]:
    return tuple(RecordRef(RecordKind.SUBSCRIPTION, i) for i in ids)


def monitoring_error(schedules, as_of=dec(14), history=()):
    with pytest.raises(InvalidMonitoringError) as info:
        run(schedules, as_of, history)
    return info.value


def test_conflicting_schedules_name_every_conflicting_subscription():
    err = monitoring_error(
        [sched("zeta"), sched("zeta", renewal=dec(22)), sched("alpha"), sched("alpha", renewal=dec(23)), sched("ok")]
    )
    assert err.reason is Why.CONFLICTING_SCHEDULES and err.record_refs == subs("alpha", "zeta")


def test_history_for_unknown_subscriptions_names_them():
    err = monitoring_error([sched()], history=[rec(7, sub="zeta"), rec(3, sub="alpha"), rec(1)])
    assert err.reason is Why.UNKNOWN_SUBSCRIPTION_IN_HISTORY and err.record_refs == subs("alpha", "zeta")


def test_conflicting_history_names_the_subscription_but_no_dates_or_leads():
    err = monitoring_error([sched()], history=[rec(7, DS.DELIVERED), rec(7, DS.QUEUED)])
    assert err.reason is Why.CONFLICTING_HISTORY and err.record_refs == subs("canva")
    assert "2026, 12, 21" in str(err)  # the internal (never public) message holds the date …
    for ref in err.record_refs:  # … the structured refs never do
        assert "2026" not in ref.ref_id and ref.source is None


def test_request_wide_error_has_a_reason_but_no_refs():
    err = monitoring_error([sched()], as_of=MIN_AS_OF - timedelta(days=1))
    assert err.reason is Why.AS_OF_OUT_OF_RANGE and err.record_refs == () and err.refs_truncated is False


def test_monitoring_refs_are_capped_and_order_independent():
    schedules = [s for n in range(30) for s in (sched(f"s{n:02}"), sched(f"s{n:02}", renewal=dec(22)))]
    shuffled = schedules[:]
    random.Random(3).shuffle(shuffled)
    for batch in (schedules, shuffled):
        err = monitoring_error(batch)
        assert err.record_refs == subs(*(f"s{n:02}" for n in range(20))) and err.refs_truncated is True


def test_monitoring_construction_errors_have_no_refs_and_stay_compatible():
    with pytest.raises(InvalidMonitoringError) as info:
        sched(sub="bad id")
    assert info.value.reason is None and info.value.record_refs == ()
    plain = InvalidMonitoringError("message")
    assert str(plain) == "message" and plain.args == ("message",) and isinstance(plain, ValueError)
