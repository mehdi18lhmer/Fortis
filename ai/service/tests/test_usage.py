"""Unit tests for the Usage Analyzer (Milestone 2).

All fixtures are synthetic (ARCHITECTURE.md §0 rule 9). Sources are hypothetical.
"""

from __future__ import annotations

import dataclasses
import random
from datetime import date, datetime, timedelta
from fractions import Fraction

import pytest

from fortis_ai.analyzers.usage import (
    ANALYZER_VERSION,
    CrossDeviceUsage,
    DateRange,
    DeviceUsage,
    ObservationScope,
    OverlapStatus,
    ServiceUsage,
    UsageLimitation as L,
    UsageReport,
    analyze_usage,
)
from fortis_ai.schemas.usage import (
    MAX_OBSERVED_SECONDS_PER_DAY,
    ConflictingEventError,
    CoveragePolicy,
    CoverageState as C,
    DailyUsageSummary,
    DayCoverage,
    InvalidUsageError,
    ObservationWindow,
    SourceCoverage,
    UsageSource,
)

TZ = "Africa/Casablanca"
NOV1 = date(2026, 11, 1)
WINDOW = ObservationWindow(NOV1, date(2026, 11, 30), TZ)  # 30 days
#: Test-only policy. Not a product threshold (ADR 0003: no universal adequacy threshold).
TEST_POLICY = CoveragePolicy("test-policy-v1", Fraction(9, 10))


def d(n: int) -> date:
    """November n, 2026."""
    return NOV1 + timedelta(days=n - 1)


def cov(
    device: str = "phone-1",
    services=("canva",),
    start: date = date(2026, 10, 1),
    synced: date | None = date(2026, 11, 30),
    revoked: date | None = None,
    tz: str = TZ,
    source: UsageSource = UsageSource.TEST_FIXTURE,
) -> SourceCoverage:
    return SourceCoverage(source, device, tz, frozenset(services), start, synced, revoked)


def row(
    event: str,
    day: date,
    seconds: int,
    device: str = "phone-1",
    service: str = "canva",
    full: bool = True,
    tz: str = TZ,
    source: UsageSource = UsageSource.TEST_FIXTURE,
) -> DailyUsageSummary:
    coverage = DayCoverage.FULL_DAY if full else DayCoverage.PARTIAL_DAY
    return DailyUsageSummary(event, source, device, service, day, tz, seconds, coverage)


def full_month(device: str = "phone-1", service: str = "canva", active: dict[int, int] | None = None, tz: str = TZ):
    """30 full-day rows; `active` maps day number -> seconds, other days are verified zeros."""
    active = active or {}
    return [row(f"{device}-{service}-{n}", d(n), active.get(n, 0), device, service, tz=tz) for n in range(1, 31)]


# === schema validation ===================================================================


class TestSummaryValidation:
    def test_valid_summary_and_string_day(self):
        s = row("e1", "2026-11-05", 600)  # type: ignore[arg-type]
        assert s.day == date(2026, 11, 5)
        assert s == row("e1", date(2026, 11, 5), 600)

    @pytest.mark.parametrize(
        "bad_day",
        ["2026-02-30", "2026-13-01", "2026-11-31", "20261120", "2026-W47-5", "2026-1-5", "", "  2026-11-05", 20261105, None],
    )
    def test_invalid_dates_rejected(self, bad_day):
        with pytest.raises(InvalidUsageError):
            row("e1", bad_day, 10)

    def test_datetime_is_not_a_day(self):
        with pytest.raises(InvalidUsageError, match="datetime"):
            row("e1", datetime(2026, 11, 5, 12, 0), 10)  # type: ignore[arg-type]

    @pytest.mark.parametrize("bad_seconds", [-1, -86400, MAX_OBSERVED_SECONDS_PER_DAY + 1, 1.5, 60.0, True, False, "60", None])
    def test_invalid_durations_rejected(self, bad_seconds):
        with pytest.raises(InvalidUsageError):
            row("e1", d(1), bad_seconds)

    @pytest.mark.parametrize("ok_seconds", [0, 1, MAX_OBSERVED_SECONDS_PER_DAY])
    def test_duration_boundaries_accepted(self, ok_seconds):
        assert row("e1", d(1), ok_seconds).observed_seconds == ok_seconds

    @pytest.mark.parametrize("bad_id", ["", "has space", "x" * 129, "é", None, 7, "a/b"])
    def test_invalid_ids_rejected(self, bad_id):
        with pytest.raises(InvalidUsageError):
            row(bad_id, d(1), 10)
        with pytest.raises(InvalidUsageError):
            row("e1", d(1), 10, device=bad_id)
        with pytest.raises(InvalidUsageError):
            row("e1", d(1), 10, service=bad_id)

    @pytest.mark.parametrize(
        "bad_tz", ["+01:00", "UTC+1", "GMT", "africa/casablanca", "Africa/", "", "Local", None, "A/" + "b" * 70]
    )
    def test_invalid_time_zones_rejected(self, bad_tz):
        with pytest.raises(InvalidUsageError):
            row("e1", d(1), 10, tz=bad_tz)

    @pytest.mark.parametrize(
        "ok_tz", ["UTC", "Africa/Casablanca", "Europe/Paris", "Etc/GMT+1", "America/Port-au-Prince", "America/Argentina/Buenos_Aires"]
    )
    def test_valid_time_zones_accepted(self, ok_tz):
        assert row("e1", d(1), 10, tz=ok_tz).time_zone == ok_tz

    def test_invalid_enums_rejected(self):
        with pytest.raises(InvalidUsageError):
            DailyUsageSummary("e1", "BROWSER", "p", "canva", d(1), TZ, 1, "FULL_DAY")  # type: ignore[arg-type]
        with pytest.raises(InvalidUsageError):
            DailyUsageSummary("e1", "TEST_FIXTURE", "p", "canva", d(1), TZ, 1, "SOME_DAY")  # type: ignore[arg-type]

    def test_enum_names_accepted_and_normalized(self):
        s = DailyUsageSummary("e1", "TEST_FIXTURE", "p", "canva", "2026-11-01", TZ, 1, "PARTIAL_DAY")  # type: ignore[arg-type]
        assert s.source is UsageSource.TEST_FIXTURE and s.day_coverage is DayCoverage.PARTIAL_DAY

    def test_summary_is_frozen(self):
        with pytest.raises(dataclasses.FrozenInstanceError):
            row("e1", d(1), 10).observed_seconds = 0  # type: ignore[misc]


class TestCoverageAndWindowValidation:
    def test_window_end_before_start_rejected(self):
        with pytest.raises(InvalidUsageError):
            ObservationWindow(d(5), d(4), TZ)

    def test_window_length_limits(self):
        assert ObservationWindow(d(1), d(1), TZ).days == 1
        assert ObservationWindow(date(2026, 1, 1), date(2026, 12, 31), TZ).days == 365
        assert ObservationWindow(date(2028, 1, 1), date(2028, 12, 31), TZ).days == 366
        with pytest.raises(InvalidUsageError):
            ObservationWindow(date(2026, 1, 1), date(2027, 1, 2), TZ)

    def test_window_rejects_bad_dates_and_zone(self):
        with pytest.raises(InvalidUsageError):
            ObservationWindow("2026-02-30", d(5), TZ)  # type: ignore[arg-type]
        with pytest.raises(InvalidUsageError):
            ObservationWindow(d(1), d(5), "+01:00")

    def test_coverage_rejects_string_service_set(self):
        with pytest.raises(InvalidUsageError):
            SourceCoverage(UsageSource.TEST_FIXTURE, "p", TZ, "canva", d(1))  # type: ignore[arg-type]

    def test_coverage_rejects_empty_or_invalid_services(self):
        with pytest.raises(InvalidUsageError):
            cov(services=())
        with pytest.raises(InvalidUsageError):
            cov(services=("ok", "not ok"))

    def test_coverage_accepts_any_collection_and_freezes_it(self):
        c = SourceCoverage(UsageSource.TEST_FIXTURE, "p", TZ, ["canva", "canva", "netflix"], d(1))  # type: ignore[arg-type]
        assert c.monitored_service_ids == frozenset({"canva", "netflix"})

    def test_coverage_date_order(self):
        with pytest.raises(InvalidUsageError):
            cov(start=d(10), synced=d(9))
        with pytest.raises(InvalidUsageError):
            cov(start=d(10), revoked=d(9))
        assert cov(start=d(10), revoked=d(10), synced=None).revoked_on == d(10)

    @pytest.mark.parametrize("bad_ratio", [0.9, Fraction(0), Fraction(-1, 2), Fraction(11, 10), 1, True, "9/10"])
    def test_policy_requires_explicit_fraction_in_range(self, bad_ratio):
        with pytest.raises(InvalidUsageError):
            CoveragePolicy("p1", bad_ratio)  # type: ignore[arg-type]

    def test_policy_rejects_bad_version(self):
        with pytest.raises(InvalidUsageError):
            CoveragePolicy("", Fraction(1))


# === positive usage ======================================================================


def test_positive_usage_single_device():
    rows = full_month(active={8: 840, 22: 1200})  # Canva demo: two active days
    report = analyze_usage(rows, [cov()], WINDOW)
    canva = report.service("canva")
    phone = canva.devices[0]
    assert phone.observed_seconds_total == 2040
    assert phone.active_days == 2
    assert phone.verified_zero_days == 28
    assert phone.missing_days == 0
    assert phone.last_active_day == d(22)
    assert phone.observed_day_ratio == Fraction(1) and phone.full_day_ratio == Fraction(1)
    cross = canva.cross_device
    assert cross.overlap_status is OverlapStatus.SINGLE_DEVICE
    assert cross.total_is_exact and cross.exact_seconds == 2040
    assert cross.lower_bound_seconds == cross.upper_bound_seconds == 2040
    assert cross.active_days == 2 and cross.last_active_day == d(22)
    assert canva.coverage_gaps == ()
    assert report.analyzer_version == ANALYZER_VERSION == "usage-v1"


def test_window_day_classes_always_sum_to_window_days():
    rows = [row("a", d(3), 100), row("b", d(4), 0), row("c", d(5), 0, full=False), row("d", d(6), 50, full=False)]
    report = analyze_usage(rows, [cov(start=d(2), synced=d(20))], WINDOW)
    p = report.service("canva").devices[0]
    total = p.active_days + p.verified_zero_days + p.partial_zero_days + p.missing_days + p.not_monitored_days
    assert total == p.window_days == 30
    assert (p.active_days, p.verified_zero_days, p.partial_zero_days) == (2, 1, 1)
    assert p.missing_days == 15  # Nov 2 + Nov 7..20
    assert p.not_monitored_days == 11  # Nov 1 (before start) + Nov 21..30 (after sync)


# === verified zero vs missing ============================================================


def test_missing_rows_are_unknown_not_zero():
    report = analyze_usage([], [cov()], WINDOW)
    canva = report.service("canva")
    p = canva.devices[0]
    assert p.observed_days == 0
    assert p.observed_seconds_total is None
    assert p.active_days is None
    assert p.last_active_day is None
    assert p.missing_days == 30 and p.verified_zero_days == 0
    assert p.observed_day_ratio == Fraction(0)
    assert canva.cross_device.overlap_status is OverlapStatus.NO_OBSERVATIONS
    assert canva.cross_device.exact_seconds is None and canva.cross_device.lower_bound_seconds is None
    assert L.NO_OBSERVATIONS in canva.limitations
    assert canva.coverage_gaps == (DateRange(d(1), d(30)),)


def test_verified_zero_requires_full_day_rows():
    report = analyze_usage(full_month(), [cov()], WINDOW)
    p = report.service("canva").devices[0]
    assert p.observed_seconds_total == 0
    assert p.active_days == 0
    assert p.verified_zero_days == 30
    assert report.service("canva").cross_device.exact_seconds == 0
    # Even a fully verified zero window keeps the connected-devices caveat.
    assert L.COVERAGE_LIMITED_TO_CONNECTED_DEVICES in report.service("canva").limitations


def test_partial_day_zero_is_not_a_verified_zero():
    report = analyze_usage([row("a", d(1), 0, full=False)], [cov()], WINDOW)
    p = report.service("canva").devices[0]
    assert p.verified_zero_days == 0 and p.partial_zero_days == 1
    assert L.PARTIAL_DAYS_PRESENT in report.service("canva").limitations
    assert DateRange(d(1), d(30)) in report.service("canva").coverage_gaps  # partial day isn't full evidence


def test_partial_day_activity_is_still_observed_activity():
    report = analyze_usage([row("a", d(2), 300, full=False)], [cov()], WINDOW)
    p = report.service("canva").devices[0]
    assert p.active_days == 1 and p.observed_seconds_total == 300 and p.partial_days == 1


def test_mixed_missing_and_verified_zero_days():
    rows = [row("a", d(1), 0), row("b", d(2), 60), row("c", d(4), 0)]
    p = analyze_usage(rows, [cov()], WINDOW).service("canva").devices[0]
    assert (p.verified_zero_days, p.active_days, p.missing_days) == (2, 1, 27)
    assert p.observed_seconds_total == 60


def test_empty_window_with_one_day():
    w = ObservationWindow(d(15), d(15), TZ)
    report = analyze_usage([row("a", d(14), 60)], [cov()], w)
    p = report.service("canva").devices[0]
    assert p.window_days == 1 and p.observed_days == 0 and p.missing_days == 1
    assert report.outside_window_ignored == 1


def test_service_without_any_source_is_none_connected():
    report = analyze_usage([], [cov()], WINDOW, service_ids=["adobe"])
    adobe = report.service("adobe")
    assert adobe.coverage_state is C.NONE_CONNECTED
    assert adobe.devices == ()
    assert adobe.full_day_ratio is None
    assert adobe.cross_device.overlap_status is OverlapStatus.NO_OBSERVATIONS
    assert set(adobe.limitations) == {L.COVERAGE_LIMITED_TO_CONNECTED_DEVICES, L.NO_OBSERVATIONS, L.WINDOW_NOT_FULLY_OBSERVED}


def test_coverage_gaps_are_merged_ranges():
    rows = [row(f"e{n}", d(n), 0) for n in [1, 2, 3, 7, 8, 30]]
    gaps = analyze_usage(rows, [cov()], WINDOW).service("canva").coverage_gaps
    assert gaps == (DateRange(d(4), d(6)), DateRange(d(9), d(29)))


# === duplicates and conflicts ============================================================


def test_identical_retries_are_idempotent():
    rows = full_month(active={5: 100})
    retried = rows + [rows[4], rows[4], rows[10]]
    report = analyze_usage(retried, [cov()], WINDOW)
    assert report.duplicates_ignored == 3
    assert report.service("canva").devices[0].observed_seconds_total == 100
    assert report == dataclasses.replace(analyze_usage(rows, [cov()], WINDOW), duplicates_ignored=3)


@pytest.mark.parametrize("order", ["first", "last"])
def test_same_event_id_with_different_content_is_rejected(order):
    a = row("evt-1", d(5), 100)
    b = row("evt-1", d(5), 101)
    rows = [a, b] if order == "first" else [b, a]
    with pytest.raises(ConflictingEventError, match="evt-1"):
        analyze_usage(rows, [cov()], WINDOW)


def test_same_event_id_for_different_day_is_rejected():
    with pytest.raises(ConflictingEventError):
        analyze_usage([row("evt-1", d(5), 100), row("evt-1", d(6), 100)], [cov()], WINDOW)


@pytest.mark.parametrize("order", ["first", "last"])
def test_two_event_ids_for_same_observation_are_rejected(order):
    a = row("evt-1", d(5), 100)
    b = row("evt-2", d(5), 100)
    with pytest.raises(ConflictingEventError, match="revisions"):
        analyze_usage([a, b] if order == "first" else [b, a], [cov()], WINDOW)


def test_duplicate_outside_window_is_still_deduplicated():
    early = row("old", date(2026, 10, 15), 50)
    report = analyze_usage([early, early], [cov()], WINDOW)
    assert report.duplicates_ignored == 1 and report.outside_window_ignored == 1


def test_identical_duplicate_coverage_is_tolerated_but_conflicting_is_rejected():
    assert analyze_usage([], [cov(), cov()], WINDOW).service("canva").devices[0].device_id == "phone-1"
    with pytest.raises(InvalidUsageError, match="Conflicting coverage"):
        analyze_usage([], [cov(), cov(synced=d(10))], WINDOW)


# === multiple services and devices =======================================================


def test_multiple_services_are_reported_separately_and_sorted():
    coverage = [cov(services=("spotify", "canva", "netflix"))]
    rows = [row("c1", d(1), 60, service="canva"), row("s1", d(1), 3000, service="spotify")]
    report = analyze_usage(rows, coverage, WINDOW)
    assert [s.service_id for s in report.services] == ["canva", "netflix", "spotify"]
    assert report.service("canva").cross_device.exact_seconds == 60
    assert report.service("spotify").cross_device.exact_seconds == 3000
    assert report.service("netflix").devices[0].observed_seconds_total is None
    with pytest.raises(KeyError):
        report.service("adobe")


def test_device_only_appears_for_services_it_monitors():
    coverage = [cov("phone-1", ("canva",)), cov("laptop-1", ("netflix",))]
    report = analyze_usage([], coverage, WINDOW)
    assert [x.device_id for x in report.service("canva").devices] == ["phone-1"]
    assert [x.device_id for x in report.service("netflix").devices] == ["laptop-1"]


def test_rows_for_unmonitored_service_are_rejected():
    with pytest.raises(InvalidUsageError, match="not in the device's monitored services"):
        analyze_usage([row("e1", d(1), 10, service="netflix")], [cov(services=("canva",))], WINDOW)


def test_rows_for_unknown_device_are_rejected():
    with pytest.raises(InvalidUsageError, match="no SourceCoverage"):
        analyze_usage([row("e1", d(1), 10, device="tablet-9")], [cov()], WINDOW)


def test_same_device_id_under_different_sources_is_two_devices():
    coverage = [cov(source=UsageSource.ANDROID_USAGE_STATS), cov(source=UsageSource.DESKTOP_COMPANION)]
    rows = [
        row("a", d(1), 100, source=UsageSource.ANDROID_USAGE_STATS),
        row("b", d(2), 200, source=UsageSource.DESKTOP_COMPANION),
    ]
    canva = analyze_usage(rows, coverage, WINDOW).service("canva")
    assert [x.source for x in canva.devices] == ["ANDROID_USAGE_STATS", "DESKTOP_COMPANION"]
    assert canva.cross_device.overlap_status is OverlapStatus.NO_SHARED_ACTIVE_DAYS
    assert canva.cross_device.exact_seconds == 300


# === cross-device overlap ================================================================


def test_devices_active_on_different_days_sum_exactly():
    coverage = [cov("phone-1"), cov("laptop-1")]
    rows = [row("p1", d(1), 600, "phone-1"), row("l2", d(2), 900, "laptop-1"), row("l1", d(1), 0, "laptop-1")]
    cross = analyze_usage(rows, coverage, WINDOW).service("canva").cross_device
    assert cross.overlap_status is OverlapStatus.NO_SHARED_ACTIVE_DAYS
    assert cross.total_is_exact and cross.exact_seconds == 1500
    assert cross.active_days == 2 and cross.observed_days == 2


def test_same_day_activity_on_two_devices_gives_bounds_not_a_total():
    coverage = [cov("phone-1"), cov("laptop-1")]
    rows = [
        row("p1", d(1), 600, "phone-1"),
        row("l1", d(1), 900, "laptop-1"),  # shared day: overlap unknown
        row("p2", d(2), 300, "phone-1"),  # phone only
    ]
    canva = analyze_usage(rows, coverage, WINDOW).service("canva")
    cross = canva.cross_device
    assert cross.overlap_status is OverlapStatus.UNDETERMINED
    assert cross.total_is_exact is False and cross.exact_seconds is None
    assert cross.lower_bound_seconds == 900 + 300  # full overlap on Nov 1
    assert cross.upper_bound_seconds == 1500 + 300  # no overlap on Nov 1
    assert cross.active_days == 2  # active days are exact regardless of overlap
    assert L.CROSS_DEVICE_TOTAL_UNCERTAIN in canva.limitations
    assert [x.observed_seconds_total for x in canva.devices] == [900, 900]  # laptop-1, phone-1


def test_upper_bound_is_capped_at_one_day():
    coverage = [cov("phone-1"), cov("laptop-1")]
    rows = [row("p1", d(1), 60_000, "phone-1"), row("l1", d(1), 60_000, "laptop-1")]
    cross = analyze_usage(rows, coverage, WINDOW).service("canva").cross_device
    assert (cross.lower_bound_seconds, cross.upper_bound_seconds) == (60_000, 86_400)


def test_devices_in_different_time_zones_are_not_aligned():
    coverage = [cov("phone-1"), cov("laptop-1", tz="Europe/Paris")]
    rows = [row("p1", d(1), 600, "phone-1"), row("l1", d(2), 900, "laptop-1", tz="Europe/Paris")]
    canva = analyze_usage(rows, coverage, WINDOW).service("canva")
    cross = canva.cross_device
    # Different calendar days, but they can't be proven disjoint across zones.
    assert cross.overlap_status is OverlapStatus.TIME_ZONES_DIFFER
    assert cross.exact_seconds is None and not cross.total_is_exact
    assert (cross.lower_bound_seconds, cross.upper_bound_seconds) == (900, 1500)
    assert cross.active_days is None and cross.observed_days is None and cross.last_active_day is None
    assert {L.TIME_ZONE_MISMATCH, L.CROSS_DEVICE_TOTAL_UNCERTAIN} <= set(canva.limitations)
    laptop = canva.devices[0]
    assert laptop.device_id == "laptop-1" and laptop.time_zone_matches_window is False


def test_same_offset_different_zone_names_are_not_equivalent():
    coverage = [cov("phone-1", tz="Etc/UTC"), cov("laptop-1", tz="UTC")]
    rows = [row("p1", d(1), 600, "phone-1", tz="Etc/UTC"), row("l1", d(2), 900, "laptop-1", tz="UTC")]
    cross = analyze_usage(rows, coverage, ObservationWindow(d(1), d(30), "UTC")).service("canva").cross_device
    assert cross.overlap_status is OverlapStatus.TIME_ZONES_DIFFER


def test_single_device_in_other_zone_than_window_is_not_exact():
    # Regression (found in review): a lone Paris device was reported as an exact total
    # over a Casablanca window, although its local dates don't align with the window's.
    canva = analyze_usage([row("p1", d(1), 600, tz="Europe/Paris")], [cov(tz="Europe/Paris")], WINDOW).service("canva")
    cross = canva.cross_device
    assert cross.overlap_status is OverlapStatus.TIME_ZONES_DIFFER
    assert cross.total_is_exact is False and cross.exact_seconds is None
    assert (cross.lower_bound_seconds, cross.upper_bound_seconds) == (600, 600)
    assert canva.devices[0].observed_seconds_total == 600  # per-device result is still given
    assert L.TIME_ZONE_MISMATCH in canva.limitations


def test_row_time_zone_must_match_device_declaration():
    with pytest.raises(InvalidUsageError, match="time zone"):
        analyze_usage([row("p1", d(1), 600, tz="Europe/Paris")], [cov()], WINDOW)


def test_mismatched_zone_device_cannot_make_coverage_adequate():
    coverage = [cov("phone-1", tz="Europe/Paris")]
    rows = full_month(tz="Europe/Paris")
    canva = analyze_usage(rows, coverage, WINDOW, TEST_POLICY).service("canva")
    assert canva.devices[0].coverage_state is C.PARTIAL
    assert canva.coverage_state is C.UNKNOWN
    assert canva.full_day_ratio is None
    assert canva.coverage_gaps == (DateRange(d(1), d(30)),)


# === coverage states, policy, stale and revoked ==========================================


def test_no_policy_means_at_most_partial():
    canva = analyze_usage(full_month(), [cov()], WINDOW).service("canva")
    assert canva.coverage_state is C.PARTIAL
    assert canva.devices[0].coverage_state is C.PARTIAL
    assert L.NO_ADEQUACY_POLICY in canva.limitations


def test_explicit_policy_met_gives_adequate():
    report = analyze_usage(full_month(), [cov()], WINDOW, TEST_POLICY)
    canva = report.service("canva")
    assert canva.coverage_state is C.ADEQUATE_FOR_WINDOW
    assert canva.devices[0].coverage_state is C.ADEQUATE_FOR_WINDOW
    assert report.policy_version == "test-policy-v1"
    assert L.NO_ADEQUACY_POLICY not in canva.limitations


def test_explicit_policy_not_met_gives_partial():
    rows = full_month()[:26]  # 26/30 < 9/10
    canva = analyze_usage(rows, [cov()], WINDOW, TEST_POLICY).service("canva")
    assert canva.coverage_state is C.PARTIAL
    assert canva.full_day_ratio == Fraction(26, 30)


def test_policy_threshold_is_inclusive():
    rows = full_month()[:27]  # exactly 27/30 == 9/10
    assert analyze_usage(rows, [cov()], WINDOW, TEST_POLICY).service("canva").coverage_state is C.ADEQUATE_FOR_WINDOW


def test_stale_source():
    rows = [row(f"e{n}", d(n), 60) for n in range(1, 21)]
    canva = analyze_usage(rows, [cov(synced=d(20))], WINDOW, TEST_POLICY).service("canva")
    p = canva.devices[0]
    assert p.coverage_state is C.STALE and canva.coverage_state is C.STALE
    assert p.not_monitored_days == 10 and p.missing_days == 0  # after sync: not monitored yet, not missing
    assert L.SOURCE_STALE in canva.limitations


def test_rows_after_sync_point_are_rejected():
    with pytest.raises(InvalidUsageError, match="sync point"):
        analyze_usage([row("e1", d(21), 60)], [cov(synced=d(20))], WINDOW)


def test_unknown_sync_status():
    canva = analyze_usage([row("e1", d(3), 60)], [cov(synced=None)], WINDOW).service("canva")
    assert canva.coverage_state is C.UNKNOWN and canva.devices[0].coverage_state is C.UNKNOWN
    assert L.SYNC_STATUS_UNKNOWN in canva.limitations
    assert canva.devices[0].missing_days == 29  # monitored but no rows: unknown


def test_revoked_only_source():
    rows = [row(f"e{n}", d(n), 120) for n in range(1, 11)]
    canva = analyze_usage(rows, [cov(revoked=d(11))], WINDOW, TEST_POLICY).service("canva")
    p = canva.devices[0]
    assert p.coverage_state is C.REVOKED and canva.coverage_state is C.REVOKED
    assert p.observed_seconds_total == 1200  # activity before revocation is kept
    assert p.not_monitored_days == 20 and p.missing_days == 0  # after revocation: not zero, not missing
    assert L.SOURCE_REVOKED in canva.limitations and L.HISTORICAL_SOURCE_REVOKED not in canva.limitations


@pytest.mark.parametrize("day", [11, 12, 30])
def test_no_activity_counted_on_or_after_revocation(day):
    with pytest.raises(InvalidUsageError, match="revocation"):
        analyze_usage([row("e1", d(day), 60)], [cov(revoked=d(11))], WINDOW)


def test_no_activity_counted_before_monitoring_started():
    with pytest.raises(InvalidUsageError, match="before monitoring started"):
        analyze_usage([row("e1", d(4), 60)], [cov(start=d(5))], WINDOW)
    p = analyze_usage([row("e1", d(5), 60)], [cov(start=d(5))], WINDOW).service("canva").devices[0]
    assert p.not_monitored_days == 4


def test_historical_revocation_does_not_invalidate_current_adequate_device():
    old_phone = cov("old-phone", start=date(2026, 9, 1), revoked=d(16), synced=d(15))
    new_phone = cov("new-phone", start=d(16))
    rows = [row(f"o{n}", d(n), 300, "old-phone") for n in range(1, 16)]
    rows += [row(f"n{n}", d(n), 400, "new-phone") for n in range(16, 31)]
    canva = analyze_usage(rows, [old_phone, new_phone], WINDOW, TEST_POLICY).service("canva")
    by_id = {x.device_id: x for x in canva.devices}
    assert by_id["old-phone"].coverage_state is C.REVOKED  # device-level status preserved
    assert by_id["new-phone"].coverage_state is C.PARTIAL  # only 15/30 days on its own
    assert canva.coverage_state is C.ADEQUATE_FOR_WINDOW  # union: all 30 days fully observed
    assert canva.coverage_gaps == ()
    assert L.HISTORICAL_SOURCE_REVOKED in canva.limitations and L.SOURCE_REVOKED not in canva.limitations
    assert canva.cross_device.overlap_status is OverlapStatus.NO_SHARED_ACTIVE_DAYS
    assert canva.cross_device.exact_seconds == 15 * 300 + 15 * 400


def test_historical_revocation_with_gap_is_reported_separately():
    old_phone = cov("old-phone", start=date(2026, 9, 1), revoked=d(11), synced=d(10))
    new_phone = cov("new-phone", start=d(21))
    rows = [row(f"o{n}", d(n), 0, "old-phone") for n in range(1, 11)]
    rows += [row(f"n{n}", d(n), 0, "new-phone") for n in range(21, 31)]
    canva = analyze_usage(rows, [old_phone, new_phone], WINDOW, TEST_POLICY).service("canva")
    assert canva.coverage_state is C.PARTIAL  # 20/30 fully observed < 9/10
    assert canva.coverage_gaps == (DateRange(d(11), d(20)),)
    assert L.HISTORICAL_SOURCE_REVOKED in canva.limitations


def test_device_started_after_window_is_not_connected_for_window():
    canva = analyze_usage([], [cov(start=date(2026, 12, 5), synced=None)], WINDOW).service("canva")
    assert canva.devices[0].coverage_state is C.NONE_CONNECTED
    assert canva.coverage_state is C.NONE_CONNECTED
    assert canva.devices[0].not_monitored_days == 30


def test_stale_second_device_does_not_downgrade_fresh_device():
    coverage = [cov("phone-1"), cov("laptop-1", synced=d(10))]
    canva = analyze_usage(full_month("phone-1"), coverage, WINDOW, TEST_POLICY).service("canva")
    assert canva.coverage_state is C.ADEQUATE_FOR_WINDOW
    assert {x.device_id: x.coverage_state for x in canva.devices} == {"laptop-1": C.STALE, "phone-1": C.ADEQUATE_FOR_WINDOW}
    assert L.SOURCE_STALE in canva.limitations


# === outside-window rows =================================================================


def test_rows_outside_window_are_validated_then_ignored():
    rows = [row("old", date(2026, 10, 20), 500), row("new", d(2), 60)]
    report = analyze_usage(rows, [cov()], WINDOW)
    assert report.outside_window_ignored == 1
    assert report.service("canva").devices[0].observed_seconds_total == 60
    with pytest.raises(InvalidUsageError):  # still checked against monitoring start
        analyze_usage([row("old", date(2026, 9, 20), 500)], [cov()], WINDOW)


# === determinism and order independence ==================================================


def _scenario():
    coverage = [
        cov("phone-1", ("canva", "spotify")),
        cov("laptop-1", ("canva",), synced=d(25)),
        cov("old-tab", ("spotify",), start=date(2026, 8, 1), revoked=d(10), synced=d(9)),
    ]
    rows = full_month("phone-1", "canva", {3: 100, 4: 200, 9: 50})
    rows += [row(f"l{n}", d(n), 30 * n, "laptop-1") for n in range(1, 26, 2)]
    rows += [row(f"s{n}", d(n), 1000, "phone-1", "spotify", full=n % 2 == 0) for n in range(10, 31)]
    rows += [row(f"t{n}", d(n), 400, "old-tab", "spotify") for n in range(1, 10)]
    return rows, coverage


def test_output_is_independent_of_input_order():
    rows, coverage = _scenario()
    expected = analyze_usage(rows, coverage, WINDOW, TEST_POLICY, ["adobe"])
    rng = random.Random(42)
    for _ in range(25):
        r, c = rows[:], coverage[:]
        rng.shuffle(r)
        rng.shuffle(c)
        extra = r[: rng.randint(0, 5)]  # identical retries mixed in
        result = analyze_usage(r + extra, c, WINDOW, TEST_POLICY, ["adobe"])
        assert dataclasses.replace(result, duplicates_ignored=0) == dataclasses.replace(expected, duplicates_ignored=0)
        assert result.duplicates_ignored == len(extra)


def test_errors_are_deterministic_regardless_of_order():
    rows = [row("b", d(5), 1), row("b", d(5), 2), row("a", d(6), 1), row("a", d(6), 2)]
    messages = set()
    rng = random.Random(7)
    for _ in range(10):
        rng.shuffle(rows)
        with pytest.raises(ConflictingEventError) as info:
            analyze_usage(rows, [cov()], WINDOW)
        messages.add(str(info.value))
    assert messages == {"Event ID 'a' was received with different content; refusing to choose one."}


def test_scenario_values():
    rows, coverage = _scenario()
    report = analyze_usage(rows, coverage, WINDOW, TEST_POLICY, ["adobe"])
    canva = report.service("canva")
    assert canva.cross_device.overlap_status is OverlapStatus.UNDETERMINED  # Nov 3 and 9 shared
    assert canva.coverage_state is C.ADEQUATE_FOR_WINDOW  # phone fresh with 30 full days
    spotify = report.service("spotify")
    assert spotify.coverage_state is C.PARTIAL  # Nov 1-9 old tab + 11 even days on phone: 20/30 < 9/10
    assert spotify.full_day_ratio == Fraction(20, 30)
    assert L.HISTORICAL_SOURCE_REVOKED in spotify.limitations
    assert report.service("adobe").coverage_state is C.NONE_CONNECTED


# === result structure ====================================================================


def test_results_are_frozen_and_hashable():
    report = analyze_usage(*_scenario(), WINDOW)
    hash(report.services)
    for obj in (report, report.services[0], report.services[0].devices[0], report.services[0].cross_device):
        with pytest.raises(dataclasses.FrozenInstanceError):
            setattr(obj, dataclasses.fields(obj)[0].name, None)


def test_no_field_claims_payment_subscription_status_or_non_use():
    forbidden = ("paid", "pay", "charge", "subscri", "cancel", "unused", "non_use", "never")
    for cls in (UsageReport, ServiceUsage, DeviceUsage, CrossDeviceUsage):
        for f in dataclasses.fields(cls):
            assert not any(word in f.name.lower() for word in forbidden), (cls.__name__, f.name)
    for member in L:
        assert not any(word in member.value.lower() for word in forbidden)


def test_every_service_carries_the_connected_devices_caveat():
    report = analyze_usage(*_scenario(), WINDOW, TEST_POLICY, ["adobe"])
    assert all(s.limitations[0] is L.COVERAGE_LIMITED_TO_CONNECTED_DEVICES for s in report.services)


def test_evidence_event_ids_are_sorted_and_complete():
    rows = [row("z", d(2), 1), row("a", d(1), 1), row("m", d(3), 0)]
    canva = analyze_usage(rows, [cov()], WINDOW).service("canva")
    assert canva.evidence_event_ids == ("a", "m", "z")


def test_wrong_input_types_raise_type_error():
    with pytest.raises(TypeError):
        analyze_usage([{"event_id": "x"}], [cov()], WINDOW)  # type: ignore[list-item]
    with pytest.raises(TypeError):
        analyze_usage([], [{"device_id": "x"}], WINDOW)  # type: ignore[list-item]
    with pytest.raises(TypeError):
        analyze_usage([], [cov()], (d(1), d(30)))  # type: ignore[arg-type]
    with pytest.raises(TypeError):
        analyze_usage([], [cov()], WINDOW, policy=Fraction(1))  # type: ignore[arg-type]
    with pytest.raises(TypeError):
        analyze_usage([], [cov()], WINDOW, service_ids="adobe")
    with pytest.raises(InvalidUsageError):
        analyze_usage([], [cov()], WINDOW, service_ids=["not valid"])


# === Final quality pass (Milestone 2 review) =============================================


# --- partial-day activity is not full-day evidence ---------------------------------------


def test_regression_positive_partial_days_do_not_count_as_full_day_coverage():
    # 30 days of real activity, but monitoring was only partial each day.
    rows = [row(f"e{n}", d(n), 1800, full=False) for n in range(1, 31)]
    canva = analyze_usage(rows, [cov()], WINDOW, TEST_POLICY).service("canva")
    phone = canva.devices[0]
    assert phone.active_days == 30 and phone.observed_seconds_total == 30 * 1800  # activity is still observed
    assert phone.full_days == 0 and phone.full_day_ratio == Fraction(0)
    assert canva.full_day_ratio == Fraction(0)
    assert phone.coverage_state is C.PARTIAL and canva.coverage_state is C.PARTIAL
    assert canva.coverage_gaps == (DateRange(d(1), d(30)),)
    assert L.PARTIAL_DAYS_PRESENT in canva.limitations


def test_regression_partial_days_cannot_tip_coverage_over_the_policy_threshold():
    # 26 full days + 4 positive partial days: 26/30 < 9/10. Counting partial days would give 30/30.
    rows = [row(f"f{n}", d(n), 0) for n in range(1, 27)]
    rows += [row(f"p{n}", d(n), 900, full=False) for n in range(27, 31)]
    canva = analyze_usage(rows, [cov()], WINDOW, TEST_POLICY).service("canva")
    assert canva.full_day_ratio == Fraction(26, 30)
    assert canva.coverage_state is C.PARTIAL
    assert canva.devices[0].coverage_state is C.PARTIAL
    assert canva.coverage_gaps == (DateRange(d(27), d(30)),)


def test_full_day_on_another_device_covers_a_partial_day():
    coverage = [cov("phone-1"), cov("laptop-1")]
    rows = [row(f"p{n}", d(n), 600, "phone-1", full=False) for n in range(1, 31)]
    rows += [row(f"l{n}", d(n), 0, "laptop-1") for n in range(1, 31)]
    canva = analyze_usage(rows, coverage, WINDOW, TEST_POLICY).service("canva")
    assert canva.full_day_ratio == Fraction(1)  # each day fully observed by the laptop
    assert canva.coverage_state is C.ADEQUATE_FOR_WINDOW


# --- cross-device scope when time zones differ ------------------------------------------


def test_cross_device_scope_in_window_time_zone():
    cross = analyze_usage([row("e1", d(1), 60)], [cov()], WINDOW).service("canva").cross_device
    assert cross.observation_scope is ObservationScope.WINDOW_TIME_ZONE


def test_no_observations_has_no_scope():
    assert analyze_usage([], [cov()], WINDOW).service("canva").cross_device.observation_scope is None


def test_other_zone_rows_are_selected_by_their_own_local_dates():
    # Tokyo is ahead of Casablanca: the Tokyo row dated Dec 1 is excluded although part of
    # that Tokyo day falls on Nov 30 in Casablanca; the Tokyo row dated Nov 1 is included
    # although part of it falls on Oct 31 in Casablanca. Bounds describe the included rows.
    tokyo = "Asia/Tokyo"
    coverage = [cov("phone-1"), cov("tablet-1", tz=tokyo, synced=date(2026, 12, 1))]
    rows = [
        row("p1", d(15), 1000, "phone-1"),
        row("t-nov1", d(1), 500, "tablet-1", tz=tokyo),
        row("t-dec1", date(2026, 12, 1), 700, "tablet-1", tz=tokyo),
    ]
    report = analyze_usage(rows, coverage, WINDOW)
    cross = report.service("canva").cross_device
    assert report.outside_window_ignored == 1
    assert cross.overlap_status is OverlapStatus.TIME_ZONES_DIFFER
    assert cross.observation_scope is ObservationScope.DEVICE_LOCAL_DATES
    assert cross.total_is_exact is False and cross.exact_seconds is None
    assert (cross.lower_bound_seconds, cross.upper_bound_seconds) == (1000, 1500)
    assert "not necessarily to activity inside the window" in cross.assumption


def test_exact_assumption_text_is_limited_to_included_observations():
    rows = [row("p1", d(1), 60, "phone-1"), row("l2", d(2), 60, "laptop-1")]
    report = analyze_usage(rows, [cov("phone-1"), cov("laptop-1")], WINDOW)
    assert "included observations" in report.service("canva").cross_device.assumption
    assert "included observations" in analyze_usage(rows[:1], [cov()], WINDOW).service("canva").cross_device.assumption


# --- identifier assumptions --------------------------------------------------------------


def test_service_ids_are_exact_and_case_sensitive():
    coverage = [cov("phone-1", ("canva", "Canva"))]
    rows = [row("a", d(1), 60, service="canva"), row("b", d(1), 90, service="Canva")]
    report = analyze_usage(rows, coverage, WINDOW)
    assert [s.service_id for s in report.services] == ["Canva", "canva"]  # not merged
    assert report.service("canva").cross_device.exact_seconds == 60
    assert report.service("Canva").cross_device.exact_seconds == 90


def test_event_ids_must_be_unique_across_devices():
    coverage = [cov("phone-1"), cov("laptop-1")]
    rows = [row("evt-1", d(1), 60, "phone-1"), row("evt-1", d(1), 60, "laptop-1")]
    with pytest.raises(ConflictingEventError, match="evt-1"):
        analyze_usage(rows, coverage, WINDOW)


# --- validation edge cases ---------------------------------------------------------------


@pytest.mark.parametrize(
    "bad_tz",
    [
        "Africa/Casablanca\n",
        "Africa//Casablanca",
        "Africa/Casablanca/",
        "/Africa/Casablanca",
        "Africa/Casa blanca",
        "Ａfrica/Casablanca",  # full-width letter
        "Africa/Casablanca ",
        "CET",
        "Etc/GMT+1 ",
        "A/B/C/D",  # deeper than IANA's 3 levels
        "utc",
    ],
)
def test_malformed_time_zones_rejected_everywhere(bad_tz):
    with pytest.raises(InvalidUsageError):
        row("e1", d(1), 10, tz=bad_tz)
    with pytest.raises(InvalidUsageError):
        cov(tz=bad_tz)
    with pytest.raises(InvalidUsageError):
        ObservationWindow(d(1), d(2), bad_tz)


@pytest.mark.parametrize("zone", ["AFRICA/CASABLANCA", "Africa/casablanca", "Foo/Bar"])
def test_zone_must_be_an_exact_tzdata_name(zone):
    # Formerly accepted (format-only validation). ZoneInfo() alone would accept the
    # wrongly cased names on a case-insensitive filesystem (default macOS).
    with pytest.raises(InvalidUsageError, match="IANA database"):
        row("e1", d(1), 60, tz=zone)


def test_different_real_zone_name_is_a_different_zone():
    other = "Africa/El_Aaiun"  # real zone, same offset as the window zone, different name
    canva = analyze_usage([row("e1", d(1), 60, tz=other)], [cov(tz=other)], WINDOW).service("canva")
    assert canva.devices[0].time_zone_matches_window is False
    assert canva.cross_device.overlap_status is OverlapStatus.TIME_ZONES_DIFFER


def test_regression_revoked_at_calendar_minimum_does_not_overflow():
    # Previously last_monitored_day() computed revoked_on - 1 day and raised OverflowError.
    earliest = date.min
    c = cov(start=earliest, revoked=earliest, synced=None)
    assert c.last_monitored_day(d(30)) is None
    assert not c.monitors(earliest)
    p = analyze_usage([], [c], WINDOW).service("canva").devices[0]
    assert p.coverage_state is C.REVOKED and p.not_monitored_days == 30 and p.missing_days == 0


def test_last_monitored_day_and_monitors_agree():
    cases = [
        cov(start=d(5), synced=d(20)),
        cov(start=d(5), synced=None, revoked=d(12)),
        cov(start=d(5), synced=d(25), revoked=d(12)),
        cov(start=d(5), synced=d(5)),
        cov(start=d(5), revoked=d(5), synced=None),
        cov(start=date(2026, 12, 3), synced=None),
    ]
    for c in cases:
        last = c.last_monitored_day(WINDOW.end)
        monitored = [day for day in WINDOW.iter_days() if c.monitors(day)]
        assert (monitored[-1] if monitored else None) == last


def test_equal_coverage_with_reordered_services_is_the_same_record():
    a = SourceCoverage(UsageSource.TEST_FIXTURE, "p", TZ, ["canva", "spotify"], d(1))  # type: ignore[arg-type]
    b = SourceCoverage(UsageSource.TEST_FIXTURE, "p", TZ, ("spotify", "canva"), d(1))  # type: ignore[arg-type]
    assert analyze_usage([], [a, b], WINDOW).services[0].devices[0].device_id == "p"


def test_conflicting_coverage_error_is_order_independent():
    items = [cov("b-dev"), cov("b-dev", synced=d(9)), cov("a-dev"), cov("a-dev", synced=d(8))]
    messages = set()
    rng = random.Random(3)
    for _ in range(10):
        rng.shuffle(items)
        with pytest.raises(InvalidUsageError) as info:
            analyze_usage([], items, WINDOW)
        messages.add(str(info.value))
    assert messages == {"Conflicting coverage metadata for device ('TEST_FIXTURE', 'a-dev')."}


def test_monitoring_period_boundaries_are_inclusive_where_documented():
    c = cov(start=d(5), synced=d(20), revoked=d(25))
    ok = [row("start", d(5), 10), row("synced", d(20), 10)]
    assert analyze_usage(ok, [c], WINDOW).service("canva").devices[0].active_days == 2
    for bad_day, reason in [(d(4), "before monitoring started"), (d(21), "sync point")]:
        with pytest.raises(InvalidUsageError, match=reason):
            analyze_usage([row("x", bad_day, 10)], [c], WINDOW)
    with pytest.raises(InvalidUsageError, match="revocation"):  # revoked check, synced unknown
        analyze_usage([row("x", d(25), 10)], [cov(start=d(5), synced=None, revoked=d(25))], WINDOW)


def test_rows_outside_window_after_revocation_are_still_rejected():
    c = cov(start=date(2026, 10, 1), revoked=date(2026, 10, 20), synced=None)
    with pytest.raises(InvalidUsageError, match="revocation"):
        analyze_usage([row("late", date(2026, 10, 25), 10)], [c], WINDOW)


# === review corrections: structured error details =========================================

import pickle  # noqa: E402

from fortis_ai.schemas import time_zones as tz_module  # noqa: E402
from fortis_ai.schemas.errors import MAX_RECORD_REFS, ErrorReason as Why, RecordKind, RecordRef  # noqa: E402


def events(*ids: str) -> tuple[RecordRef, ...]:
    return tuple(RecordRef(RecordKind.USAGE_EVENT, i) for i in ids)


def raised(summaries, coverage=None, error=InvalidUsageError):
    with pytest.raises(error) as info:
        analyze_usage(summaries, [cov()] if coverage is None else coverage, WINDOW)
    return info.value


def test_conflicting_event_content_names_every_conflicting_event():
    err = raised(
        [row("e2", d(1), 10), row("e2", d(1), 11), row("e1", d(2), 10), row("e1", d(2), 12), row("e3", d(3), 5)],
        error=ConflictingEventError,
    )
    assert err.reason is Why.CONFLICTING_EVENT_CONTENT
    assert err.record_refs == events("e1", "e2") and err.refs_truncated is False


def test_duplicate_observation_names_the_clashing_events():
    err = raised([row("e9", d(1), 10), row("e4", d(1), 20)], error=ConflictingEventError)
    assert err.reason is Why.DUPLICATE_OBSERVATION and err.record_refs == events("e4", "e9")


def test_conflicting_coverage_names_the_device_with_its_source():
    err = raised([row("e1", d(1), 10)], coverage=[cov(), cov(start=date(2026, 10, 2))])
    assert err.reason is Why.CONFLICTING_COVERAGE
    assert err.record_refs == (RecordRef(RecordKind.DEVICE, "phone-1", UsageSource.TEST_FIXTURE.value),)


@pytest.mark.parametrize(
    ("bad_row", "coverage", "reason"),
    [
        (lambda: row("e1", d(1), 10, device="tablet-9"), cov(), Why.MISSING_COVERAGE),
        (lambda: row("e1", d(1), 10, tz="Europe/Paris"), cov(), Why.TIME_ZONE_MISMATCH),
        (lambda: row("e1", d(1), 10, service="spotify"), cov(), Why.UNMONITORED_SERVICE),
        (lambda: row("e1", d(1), 10), cov(start=d(5)), Why.BEFORE_MONITORING_START),
        (lambda: row("e1", d(12), 10), cov(revoked=d(10)), Why.AFTER_REVOCATION),
        (lambda: row("e1", d(12), 10), cov(synced=d(10)), Why.AFTER_SYNC_POINT),
    ],
)
def test_each_consistency_error_names_its_event(bad_row, coverage, reason):
    # e0 is valid under every coverage variant (day 6), so it must not be referenced.
    err = raised([bad_row(), row("e0", d(6), 10)], coverage=[coverage])
    assert err.reason is reason and err.record_refs == events("e1")


def test_consistency_refs_list_only_events_with_the_reported_reason():
    rows = [
        row("e3", d(1), 10, device="tablet-9"),
        row("e2", d(2), 10, service="spotify"),
        row("e1", d(3), 10, device="tablet-9"),
    ]
    err = raised(rows)
    assert err.reason is Why.MISSING_COVERAGE and err.record_refs == events("e1", "e3")
    assert "'e1'" in str(err)  # same internal message as before (smallest failing event ID)


def test_refs_are_capped_sorted_and_flag_truncation():
    rows = [row(f"e{n:02}", d(1 + n % 28), 10, device="tablet-9") for n in range(25)]
    random.Random(7).shuffle(rows)
    err = raised(rows)
    assert len(err.record_refs) == MAX_RECORD_REFS == 20 and err.refs_truncated is True
    assert err.record_refs == events(*(f"e{n:02}" for n in range(20)))


def test_refs_do_not_depend_on_input_order():
    rows = [row("e5", d(1), 10, device="t-1"), row("e3", d(2), 10, device="t-2"), row("e8", d(3), 10, device="t-1")]
    baseline = raised(rows).record_refs
    for seed in range(5):
        shuffled = rows[:]
        random.Random(seed).shuffle(shuffled)
        assert raised(shuffled).record_refs == baseline == events("e3", "e5", "e8")


def test_construction_errors_have_no_reason_or_refs():
    with pytest.raises(InvalidUsageError) as info:
        row("bad id", d(1), 10)
    assert info.value.reason is None and info.value.record_refs == () and info.value.refs_truncated is False


def test_refs_hold_only_opaque_ids_never_values():
    err = raised([row("e1", d(12), 4321, tz="Europe/Paris")], coverage=[cov()])
    for ref in err.record_refs:
        assert {f.name for f in dataclasses.fields(ref)} == {"kind", "ref_id", "source"}
        assert "2026" not in ref.ref_id and "Europe" not in ref.ref_id and "4321" not in ref.ref_id


def test_exception_stays_compatible_with_existing_callers():
    plain = InvalidUsageError("message")
    assert str(plain) == "message" and plain.args == ("message",)
    assert plain.reason is None and plain.record_refs == () and isinstance(plain, ValueError)
    assert issubclass(ConflictingEventError, InvalidUsageError)
    err = raised([row("e2", d(1), 10), row("e2", d(1), 11)], error=ConflictingEventError)
    clone = pickle.loads(pickle.dumps(err))
    assert type(clone) is ConflictingEventError and str(clone) == str(err)
    assert clone.reason is err.reason and clone.record_refs == err.record_refs


# === review corrections: time-zone database ===============================================


@pytest.fixture
def fresh_zone_cache():
    tz_module.available_time_zones.cache_clear()
    yield
    tz_module.available_time_zones.cache_clear()


def test_zone_list_comes_from_the_pinned_tzdata_package():
    zones = tz_module.available_time_zones()
    assert isinstance(zones, frozenset) and {"UTC", "Africa/Casablanca", "Europe/Paris"} <= zones
    assert "Foo/Bar" not in zones and "AFRICA/CASABLANCA" not in zones
    assert tz_module.time_zone_database_version() == "2026.6"  # keep in sync with pyproject.toml


@pytest.mark.parametrize("zone", ["UTC", "Africa/Casablanca", "US/Pacific", "Etc/GMT+1", "America/Port-au-Prince"])
def test_exact_tzdata_names_are_accepted(zone):
    assert row("e1", d(1), 10, tz=zone).time_zone == zone


@pytest.mark.parametrize("zone", ["EST", "GMT", "Factory", "CET"])
def test_database_names_that_break_the_format_rule_stay_rejected(zone):
    assert zone in tz_module.available_time_zones()
    with pytest.raises(InvalidUsageError, match="IANA time-zone name"):
        row("e1", d(1), 10, tz=zone)


def test_validation_does_not_use_zoneinfo_or_the_host_database(monkeypatch, fresh_zone_cache):
    import zoneinfo

    def forbidden(*args, **kwargs):
        raise AssertionError("ZoneInfo must not be used for validation")

    monkeypatch.setattr(zoneinfo, "ZoneInfo", forbidden)
    monkeypatch.setattr(zoneinfo, "available_timezones", forbidden)
    assert row("e1", d(1), 10, tz="Africa/Casablanca").day == d(1)  # dates are never converted


def test_missing_tzdata_package_fails_clearly(monkeypatch, fresh_zone_cache):
    def missing(package):
        raise ModuleNotFoundError(package)

    monkeypatch.setattr(tz_module.importlib.resources, "files", missing)
    with pytest.raises(tz_module.TimeZoneDatabaseUnavailableError, match="tzdata"):
        row("e1", d(1), 10)


def test_empty_zone_list_fails_clearly(monkeypatch, fresh_zone_cache):
    monkeypatch.setattr(tz_module, "_read_zone_list", lambda: "\n\n")
    with pytest.raises(tz_module.TimeZoneDatabaseUnavailableError, match="empty"):
        row("e1", d(1), 10)
    assert not issubclass(tz_module.TimeZoneDatabaseUnavailableError, ValueError)  # an environment error
