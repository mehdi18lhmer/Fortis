"""Unit tests for the in-process analysis coordinator (Milestone 4, "Orchestrator V1").

All fixtures are synthetic (ARCHITECTURE.md §0 rule 9).
"""

from __future__ import annotations

import builtins
import copy
import dataclasses
import inspect
import itertools
import random
import socket
import types
from datetime import date, datetime
from decimal import Decimal
from fractions import Fraction

import pytest

import fortis_ai.analyzers.financial as financial_module
import fortis_ai.analyzers.monitoring as monitoring_module
import fortis_ai.analyzers.usage as usage_module
import fortis_ai.orchestration.analysis as analysis_module
import fortis_ai.schemas.orchestration as orchestration_schema_module
from fortis_ai.analyzers.financial import monthly_equivalent, totals_by_currency
from fortis_ai.analyzers.monitoring import evaluate_monitoring
from fortis_ai.analyzers.usage import analyze_usage
from fortis_ai.orchestration.analysis import (
    ERROR_DESCRIPTIONS,
    ORCHESTRATOR_VERSION,
    AnalysisNote as N,
    AnalysisResult,
    ComponentError,
    ComponentName,
    ComponentResult,
    ComponentStatus as CS,
    ErrorCode as E,
    FinancialOutput,
    RunStatus as RS,
    run_analysis,
)
from fortis_ai.schemas.monitoring import (
    AlertPreferences,
    DateBasis,
    DeliveryStatus,
    ReminderKind,
    ReminderRecord,
    SubscriptionSchedule,
    SubscriptionState,
)
from fortis_ai.schemas.orchestration import (
    AnalysisRequest,
    InvalidAnalysisRequestError,
    MonitoringInput,
    PriceInput,
    UsageInput,
)
from fortis_ai.schemas.usage import (
    CoveragePolicy,
    DailyUsageSummary,
    DayCoverage,
    ObservationWindow,
    SourceCoverage,
    UsageSource,
)

TZ = "Africa/Casablanca"
AS_OF = date(2026, 12, 14)
USER = "user-001"
WINDOW = ObservationWindow(date(2026, 11, 1), date(2026, 11, 30), TZ)


# --- fixtures -----------------------------------------------------------------------------


def prices(*extra: PriceInput) -> tuple[PriceInput, ...]:
    base = (
        PriceInput("canva", "110.00", "MAD", "MONTHLY"),
        PriceInput("adobe", "2400", "MAD", "YEARLY"),
        PriceInput("figma", "12", "USD", "MONTHLY"),
    )
    return base + extra


BAD_PRICE = PriceInput("broken", "-5", "MAD", "MONTHLY")


def usage_row(event: str, day: int, seconds: int, device: str = "phone-1") -> DailyUsageSummary:
    return DailyUsageSummary(
        event, UsageSource.TEST_FIXTURE, device, "canva", date(2026, 11, day), TZ, seconds, DayCoverage.FULL_DAY
    )


def usage_input(rows=None, coverage=None, policy=None, service_ids=()) -> UsageInput:
    if rows is None:
        rows = [usage_row("u1", 8, 840), usage_row("u2", 22, 1200), usage_row("u3", 23, 0)]
    if coverage is None:
        coverage = [
            SourceCoverage(UsageSource.TEST_FIXTURE, "phone-1", TZ, frozenset({"canva"}), date(2026, 10, 1), date(2026, 11, 30))
        ]
    return UsageInput(tuple(rows), tuple(coverage), WINDOW, policy, tuple(service_ids))


BAD_USAGE_CONFLICT = lambda: usage_input(rows=[usage_row("evt-dup-77", 8, 100), usage_row("evt-dup-77", 8, 101)])  # noqa: E731
BAD_USAGE_UNKNOWN_DEVICE = lambda: usage_input(rows=[usage_row("u1", 8, 100, device="tablet-9")])  # noqa: E731

PREFS = AlertPreferences("prefs-v1", TZ, (7, 3, 1), (3, 1))


def schedules() -> tuple[SubscriptionSchedule, ...]:
    return (
        SubscriptionSchedule("canva", SubscriptionState.CONFIRMED_BILLING, date(2026, 12, 21),
                             DateBasis.STATED_ON_EVIDENCE, billing_date_time_zone=TZ, evidence_refs=("ev-1",)),
        SubscriptionSchedule("adobe", SubscriptionState.LIKELY, date(2027, 2, 1), DateBasis.USER_PROVIDED),
        SubscriptionSchedule("figma", SubscriptionState.TRIAL, trial_ends_on=date(2026, 12, 16),
                             trial_date_basis=DateBasis.STATED_ON_EVIDENCE, evidence_refs=("ev-2",)),
    )


def history() -> tuple[ReminderRecord, ...]:
    return (ReminderRecord("canva", ReminderKind.RENEWAL_UPCOMING, date(2026, 11, 21), 7, DeliveryStatus.DELIVERED),)


def monitoring_input(sched=None, hist=None, prefs=PREFS) -> MonitoringInput:
    return MonitoringInput(schedules() if sched is None else tuple(sched), prefs, history() if hist is None else tuple(hist))


BAD_MONITORING = lambda: monitoring_input(  # noqa: E731  (history for an unknown subscription)
    hist=[ReminderRecord("netflix", ReminderKind.RENEWAL_UPCOMING, date(2026, 12, 21), 7, DeliveryStatus.QUEUED)]
)


def request(**overrides) -> AnalysisRequest:
    fields = {
        "request_id": "req-001",
        "user_ref": USER,
        "as_of": AS_OF,
        "time_zone": TZ,
        "prices": prices(),
        "usage": usage_input(),
        "monitoring": monitoring_input(),
    }
    fields.update(overrides)
    return AnalysisRequest(**fields)


# === envelope validation ======================================================================


class TestEnvelope:
    @pytest.mark.parametrize("field", ["request_id", "user_ref"])
    @pytest.mark.parametrize("bad", ["", "a b", "a|b", "x" * 129, None, 7])
    def test_ids(self, field, bad):
        with pytest.raises(InvalidAnalysisRequestError):
            request(**{field: bad})

    @pytest.mark.parametrize("bad", [datetime(2026, 12, 14, 9, 0), "2026-12-32", "20261214", None, 20261214])
    def test_as_of(self, bad):
        with pytest.raises(InvalidAnalysisRequestError):
            request(as_of=bad)

    def test_as_of_string_is_parsed(self):
        assert request(as_of="2026-12-14").as_of == AS_OF

    @pytest.mark.parametrize("bad", ["+01:00", "GMT", "africa/casablanca", "", None])
    def test_time_zone_format(self, bad):
        with pytest.raises(InvalidAnalysisRequestError):
            request(time_zone=bad, usage=None, monitoring=None)

    def test_time_zone_is_format_only(self):
        # Well-formed but not a real IANA zone: accepted (documented V1 limitation).
        assert request(time_zone="Foo/Bar", usage=None, monitoring=None).time_zone == "Foo/Bar"

    def test_nothing_requested(self):
        with pytest.raises(InvalidAnalysisRequestError, match="At least one"):
            request(prices=None, usage=None, monitoring=None)

    def test_duplicate_price_subscription_ids(self):
        with pytest.raises(InvalidAnalysisRequestError, match="duplicate subscription_id 'canva'"):
            request(prices=prices(PriceInput("canva", "1", "MAD", "MONTHLY")))

    @pytest.mark.parametrize("bad", ["canva", [{"subscription_id": "canva"}], [("canva", "1", "MAD", "MONTHLY")], 5])
    def test_price_collection_types(self, bad):
        with pytest.raises(InvalidAnalysisRequestError):
            request(prices=bad)

    def test_price_subscription_id_validated(self):
        with pytest.raises(InvalidAnalysisRequestError):
            PriceInput("not valid", "1", "MAD", "MONTHLY")

    def test_usage_zone_must_match_request_zone(self):
        other = UsageInput((), (), ObservationWindow(date(2026, 11, 1), date(2026, 11, 30), "Europe/Paris"))
        with pytest.raises(InvalidAnalysisRequestError, match="usage window time zone"):
            request(usage=other)

    def test_monitoring_zone_must_match_request_zone(self):
        paris = AlertPreferences("p", "Europe/Paris", (7,), ())
        with pytest.raises(InvalidAnalysisRequestError, match="monitoring preference time zone"):
            request(monitoring=monitoring_input(prefs=paris))

    def test_usage_window_must_end_by_as_of(self):
        with pytest.raises(InvalidAnalysisRequestError, match="on or before as_of"):
            request(as_of=date(2026, 11, 29))
        assert request(as_of=date(2026, 11, 30), monitoring=None).as_of == date(2026, 11, 30)  # boundary allowed

    def test_usage_and_monitoring_need_not_share_a_window(self):
        # Usage covers November; Monitoring looks at December renewals. Allowed.
        result = run_analysis(request())
        assert result.status is RS.COMPLETED

    @pytest.mark.parametrize(
        "build",
        [
            lambda: UsageInput([{"event_id": "x"}], (), WINDOW),
            lambda: UsageInput((), ["coverage"], WINDOW),
            lambda: UsageInput((), (), (date(2026, 11, 1), date(2026, 11, 30))),
            lambda: UsageInput((), (), WINDOW, policy=Fraction(1)),
            lambda: UsageInput((), (), WINDOW, service_ids="canva"),
            lambda: UsageInput((), (), WINDOW, service_ids=[7]),
            lambda: MonitoringInput([{"subscription_id": "x"}], PREFS),
            lambda: MonitoringInput((), {"time_zone": TZ}),
            lambda: MonitoringInput((), PREFS, [("canva", 7)]),
        ],
    )
    def test_component_input_types(self, build):
        with pytest.raises(InvalidAnalysisRequestError):
            build()

    def test_wrong_component_wrappers(self):
        with pytest.raises(InvalidAnalysisRequestError):
            request(usage={"window": WINDOW})
        with pytest.raises(InvalidAnalysisRequestError):
            request(monitoring=schedules())

    def test_generators_are_frozen_into_tuples(self):
        req = request(
            prices=(p for p in prices()),
            usage=UsageInput((r for r in usage_input().summaries), iter(usage_input().coverage), WINDOW),
            monitoring=MonitoringInput((s for s in schedules()), PREFS, (h for h in history())),
        )
        assert isinstance(req.prices, tuple) and len(req.prices) == 3
        assert isinstance(req.usage.summaries, tuple) and isinstance(req.monitoring.history, tuple)
        assert run_analysis(req) == run_analysis(req)  # nothing consumed twice

    def test_request_is_frozen(self):
        with pytest.raises(dataclasses.FrozenInstanceError):
            request().user_ref = "user-002"  # type: ignore[misc]

    def test_run_analysis_requires_a_request(self):
        with pytest.raises(TypeError):
            run_analysis({"request_id": "x"})  # type: ignore[arg-type]


# === equivalence with direct analyzer calls =================================================


def test_financial_matches_direct_calls():
    result = run_analysis(request(usage=None, monitoring=None))
    output = result.financial.output
    assert isinstance(output, FinancialOutput)
    for item, price in zip(output.items, sorted(prices(), key=lambda p: p.subscription_id)):
        assert item.subscription_id == price.subscription_id
        assert item.result == monthly_equivalent(price.amount, price.currency, price.billing_cycle)
    assert output.totals == totals_by_currency(
        [monthly_equivalent(p.amount, p.currency, p.billing_cycle) for p in prices()]
    )
    assert result.financial.component_version == financial_module.ANALYZER_VERSION


def test_usage_matches_direct_call():
    u = usage_input(service_ids=["adobe"], policy=CoveragePolicy("policy-test", Fraction(1, 2)))
    result = run_analysis(request(prices=None, usage=u, monitoring=None))
    assert result.usage.output == analyze_usage(u.summaries, u.coverage, u.window, u.policy, u.service_ids)
    assert result.usage.component_version == usage_module.ANALYZER_VERSION


def test_monitoring_matches_direct_call():
    m = monitoring_input()
    result = run_analysis(request(prices=None, usage=None, monitoring=m))
    assert result.monitoring.output == evaluate_monitoring(m.schedules, m.preferences, AS_OF, USER, m.history)
    assert result.monitoring.component_version == monitoring_module.ENGINE_VERSION


# === all requested-component combinations =====================================================

_GOOD = {
    "prices": prices,
    "usage": usage_input,
    "monitoring": monitoring_input,
}
_BAD = {
    "prices": lambda: (BAD_PRICE,),
    "usage": BAD_USAGE_CONFLICT,
    "monitoring": BAD_MONITORING,
}
_NAMES = {"prices": "financial", "usage": "usage", "monitoring": "monitoring"}

_COMBINATIONS = [
    combo
    for combo in itertools.product(["absent", "ok", "fail"], repeat=3)
    if combo != ("absent", "absent", "absent")
]


@pytest.mark.parametrize("combo", _COMBINATIONS, ids=["-".join(c) for c in _COMBINATIONS])
def test_every_requested_component_combination(combo):
    fields = {}
    for key, state in zip(("prices", "usage", "monitoring"), combo):
        fields[key] = None if state == "absent" else (_GOOD if state == "ok" else _BAD)[key]()
    result = run_analysis(request(**fields))

    for key, state in zip(("prices", "usage", "monitoring"), combo):
        component = getattr(result, _NAMES[key])
        expected = {"absent": CS.NOT_REQUESTED, "ok": CS.SUCCEEDED, "fail": CS.FAILED}[state]
        assert component.status is expected
        if state == "absent":
            assert component.output is None and component.errors == () and component.component_version is None
        if state == "fail":
            assert component.errors and component.component_version is not None
    requested = [s for s in combo if s != "absent"]
    if all(s == "ok" for s in requested):
        assert result.status is RS.COMPLETED
    elif all(s == "fail" for s in requested):
        assert result.status is RS.FAILED
    else:
        assert result.status is RS.PARTIAL


@pytest.mark.parametrize(
    ("usage_state", "monitoring_state", "expected"),
    [
        ("absent", "absent", RS.PARTIAL),
        ("ok", "absent", RS.PARTIAL),
        ("fail", "fail", RS.PARTIAL),  # partial Financial still counts as some success
        ("ok", "ok", RS.PARTIAL),
    ],
)
def test_partial_financial_makes_the_run_partial(usage_state, monitoring_state, expected):
    pick = lambda key, state: None if state == "absent" else (_GOOD if state == "ok" else _BAD)[key]()  # noqa: E731
    result = run_analysis(
        request(prices=prices(BAD_PRICE), usage=pick("usage", usage_state), monitoring=pick("monitoring", monitoring_state))
    )
    assert result.financial.status is CS.PARTIAL
    assert result.status is expected


def test_not_requested_never_lowers_status():
    assert run_analysis(request(usage=None, monitoring=None)).status is RS.COMPLETED
    assert run_analysis(request(prices=None, monitoring=None)).status is RS.COMPLETED


# === Financial partial results and currencies =================================================


def test_partial_financial_totals_exclude_failed_items_and_say_so():
    bad_float = PriceInput("floaty", 9.99, "USD", "MONTHLY")
    result = run_analysis(request(prices=prices(BAD_PRICE, bad_float), usage=None, monitoring=None))
    fin = result.financial
    assert fin.status is CS.PARTIAL and result.status is RS.PARTIAL
    output = fin.output
    assert output.failed_items == 2 and output.totals_exclude_failed_items is True
    assert N.FINANCIAL_TOTALS_EXCLUDE_FAILED_ITEMS in result.notes
    assert [i.subscription_id for i in output.items] == ["adobe", "broken", "canva", "figma", "floaty"]
    errors = {i.subscription_id: i.error for i in output.items if i.error}
    assert set(errors) == {"broken", "floaty"}
    assert all(e.code is E.INVALID_PRICE_INPUT for e in errors.values())
    assert [e.item_id for e in fin.errors] == ["broken", "floaty"]
    # Totals equal the direct totals over the valid items only, per currency.
    assert output.totals == totals_by_currency(
        [monthly_equivalent(p.amount, p.currency, p.billing_cycle) for p in prices()]
    )


def test_currencies_stay_separate():
    totals = run_analysis(request(usage=None, monitoring=None)).financial.output.totals
    assert list(totals.by_currency) == ["MAD", "USD"]
    assert totals.by_currency["MAD"].monthly_total_display == Decimal("310.00")  # 110 + 2400/12
    assert totals.by_currency["USD"].monthly_total_display == Decimal("12.00")


def test_all_prices_invalid_is_failed():
    result = run_analysis(request(prices=(BAD_PRICE,), usage=None, monitoring=None))
    assert result.financial.status is CS.FAILED and result.status is RS.FAILED
    assert result.financial.output.totals.by_currency == {}
    assert result.financial.output.failed_items == 1


def test_empty_price_list_is_a_successful_empty_analysis():
    result = run_analysis(request(prices=(), usage=None, monitoring=None))
    assert result.financial.status is CS.SUCCEEDED and result.status is RS.COMPLETED
    assert result.financial.output.items == () and result.financial.output.totals.by_currency == {}


def test_unknown_price_fields_are_not_errors():
    unknown = PriceInput("mystery", None, None, "UNKNOWN")
    result = run_analysis(request(prices=prices(unknown), usage=None, monitoring=None))
    assert result.financial.status is CS.SUCCEEDED
    assert result.financial.output.totals.excluded_unknown == 1


# === Usage and Monitoring failures are independent and never drop records =====================


@pytest.mark.parametrize(
    ("build", "code"),
    [(BAD_USAGE_CONFLICT, E.CONFLICTING_USAGE_EVENTS), (BAD_USAGE_UNKNOWN_DEVICE, E.INVALID_USAGE_INPUT)],
)
def test_invalid_usage_fails_only_usage(build, code):
    result = run_analysis(request(usage=build()))
    assert result.usage.status is CS.FAILED and result.usage.output is None
    assert [e.code for e in result.usage.errors] == [code]
    assert result.financial.status is CS.SUCCEEDED and result.monitoring.status is CS.SUCCEEDED
    assert result.status is RS.PARTIAL


def test_one_bad_usage_record_fails_the_whole_usage_analysis():
    rows = list(usage_input().summaries) + [usage_row("late", 25, 60, device="tablet-9")]
    result = run_analysis(request(usage=usage_input(rows=rows)))
    assert result.usage.status is CS.FAILED  # the valid rows were not analyzed on their own


def test_invalid_monitoring_fails_only_monitoring():
    result = run_analysis(request(monitoring=BAD_MONITORING()))
    assert result.monitoring.status is CS.FAILED and result.monitoring.output is None
    assert [e.code for e in result.monitoring.errors] == [E.INVALID_MONITORING_INPUT]
    assert result.financial.status is CS.SUCCEEDED and result.usage.status is CS.SUCCEEDED


def test_monitoring_engine_limits_surface_as_monitoring_errors():
    # as_of below the engine's MIN_AS_OF is the engine's own domain error.
    early = date(1, 1, 2)
    result = run_analysis(request(as_of=early, prices=None, usage=None))
    assert result.monitoring.status is CS.FAILED and result.status is RS.FAILED


# === duplicates and ordering ====================================================================


def test_identical_duplicate_usage_records_are_passed_through_not_dropped():
    rows = list(usage_input().summaries)
    result = run_analysis(request(usage=usage_input(rows=rows + rows[:2])))
    assert result.usage.output.duplicates_ignored == 2  # counted by the Usage Analyzer itself


def test_identical_duplicate_schedules_tolerated_conflicting_fail_monitoring():
    s = schedules()
    assert run_analysis(request(monitoring=monitoring_input(sched=s + s[:1]))).monitoring.status is CS.SUCCEEDED
    changed = dataclasses.replace(s[0], next_renewal_on=date(2026, 12, 22))
    assert run_analysis(request(monitoring=monitoring_input(sched=s + (changed,)))).monitoring.status is CS.FAILED


def test_output_is_independent_of_input_order():
    expected = run_analysis(request(prices=prices(BAD_PRICE)))
    rng = random.Random(4)
    for _ in range(20):
        p = list(prices(BAD_PRICE))
        rows = list(usage_input().summaries)
        sched = list(schedules())
        rng.shuffle(p)
        rng.shuffle(rows)
        rng.shuffle(sched)
        shuffled = request(prices=tuple(p), usage=usage_input(rows=rows), monitoring=monitoring_input(sched=sched))
        assert run_analysis(shuffled) == expected


def test_repeated_runs_are_equal_and_inputs_unchanged():
    req = request(prices=prices(BAD_PRICE))
    snapshot = copy.deepcopy(req)
    first = run_analysis(req)
    second = run_analysis(req)
    assert first == second
    assert req == snapshot


# === safe error descriptions ====================================================================


def _raw_messages() -> list[str]:
    messages = []
    for call in (
        lambda: monthly_equivalent(BAD_PRICE.amount, BAD_PRICE.currency, BAD_PRICE.billing_cycle),
        lambda: analyze_usage(BAD_USAGE_CONFLICT().summaries, BAD_USAGE_CONFLICT().coverage, WINDOW),
        lambda: analyze_usage(BAD_USAGE_UNKNOWN_DEVICE().summaries, BAD_USAGE_UNKNOWN_DEVICE().coverage, WINDOW),
        lambda: evaluate_monitoring(BAD_MONITORING().schedules, PREFS, AS_OF, USER, BAD_MONITORING().history),
    ):
        with pytest.raises(ValueError) as info:
            call()
        messages.append(str(info.value))
    return messages


def test_raw_exception_messages_never_reach_the_result():
    result = run_analysis(request(prices=prices(BAD_PRICE), usage=BAD_USAGE_CONFLICT(), monitoring=BAD_MONITORING()))
    rendered = repr(result)
    for message in _raw_messages():
        assert message and message not in rendered
    errors = [*result.financial.errors, *result.usage.errors, *result.monitoring.errors]
    assert len(errors) == 3
    for error in errors:
        assert error.description == ERROR_DESCRIPTIONS[error.code]


def test_descriptions_contain_no_input_values():
    forbidden = ["-5", "evt-dup-77", "netflix", "tablet-9", USER, "canva", "MAD", "2026"]
    for code, description in ERROR_DESCRIPTIONS.items():
        assert not any(value in description for value in forbidden), code
    assert set(ERROR_DESCRIPTIONS) == set(E)


def test_error_objects_carry_no_exception_or_traceback():
    result = run_analysis(request(usage=BAD_USAGE_CONFLICT()))
    error = result.usage.errors[0]
    assert {f.name for f in dataclasses.fields(ComponentError)} == {"code", "description", "item_id"}
    assert error.item_id is None and not isinstance(error, BaseException)


# === unexpected exceptions propagate ============================================================


@pytest.mark.parametrize(
    ("module", "name", "exc"),
    [
        (financial_module, "monthly_equivalent", TypeError("bug")),
        (financial_module, "monthly_equivalent", ValueError("not a domain error")),
        (financial_module, "totals_by_currency", ValueError("not a domain error")),
        (financial_module, "totals_by_currency", RuntimeError("bug")),
        (usage_module, "analyze_usage", RuntimeError("bug")),
        (usage_module, "analyze_usage", ValueError("not a domain error")),
        (monitoring_module, "evaluate_monitoring", AssertionError("bug")),
        (monitoring_module, "evaluate_monitoring", KeyError("bug")),
        (monitoring_module, "evaluate_monitoring", ValueError("not a domain error")),
    ],
)
def test_unexpected_exceptions_propagate(monkeypatch, module, name, exc):
    def boom(*args, **kwargs):
        raise exc

    monkeypatch.setattr(module, name, boom)
    with pytest.raises(type(exc)):
        run_analysis(request())


# === Monitoring guarantees: user_ref, history, no side effects ==================================


def test_user_ref_and_history_are_passed_exactly(monkeypatch):
    seen = {}
    real = monitoring_module.evaluate_monitoring

    def spy(schedules_arg, preferences, as_of, user_ref, history_arg):
        seen.update(schedules=schedules_arg, preferences=preferences, as_of=as_of, user_ref=user_ref, history=history_arg)
        return real(schedules_arg, preferences, as_of, user_ref, history_arg)

    monkeypatch.setattr(monitoring_module, "evaluate_monitoring", spy)
    hist = history() + (
        ReminderRecord("canva", ReminderKind.RENEWAL_UPCOMING, date(2026, 12, 21), 7, DeliveryStatus.QUEUED),
    )
    req = request(monitoring=monitoring_input(hist=hist))
    result = run_analysis(req)
    assert seen["history"] is req.monitoring.history and seen["history"] == hist
    assert seen["schedules"] is req.monitoring.schedules
    assert seen["user_ref"] == USER and seen["as_of"] == AS_OF and seen["preferences"] is PREFS
    assert result.user_ref == USER and result.monitoring.output.user_ref == USER


def test_monitoring_candidates_are_returned_as_data_only():
    result = run_analysis(request())
    report = result.monitoring.output
    assert report.candidates  # canva's 7-day reminder is due on Dec 14
    direct = evaluate_monitoring(schedules(), PREFS, AS_OF, USER, history())
    assert report.candidates == direct.candidates and report.superseded == direct.superseded


def test_no_clock_random_filesystem_or_network_at_runtime(monkeypatch):
    def forbidden(*args, **kwargs):
        raise AssertionError("side effect attempted")

    import os
    import time

    monkeypatch.setattr(builtins, "open", forbidden)
    monkeypatch.setattr(socket, "socket", forbidden)
    monkeypatch.setattr(socket, "create_connection", forbidden)
    monkeypatch.setattr(os, "open", forbidden)
    monkeypatch.setattr(time, "time", forbidden)
    monkeypatch.setattr(time, "monotonic", forbidden)
    monkeypatch.setattr(random, "random", forbidden)
    monkeypatch.setattr(random, "randint", forbidden)
    result = run_analysis(request(prices=prices(BAD_PRICE), usage=BAD_USAGE_CONFLICT()))
    assert result.status is RS.PARTIAL


@pytest.mark.parametrize("module", [analysis_module, orchestration_schema_module])
def test_coordinator_source_has_no_side_effect_imports_or_calls(module):
    banned_modules = {"os", "sys", "time", "random", "socket", "urllib", "http", "subprocess", "pathlib", "logging", "uuid", "smtplib", "requests"}
    imported = {v.__name__.split(".")[0] for v in vars(module).values() if isinstance(v, types.ModuleType)}
    assert not imported & banned_modules
    source = inspect.getsource(module)
    for call in ("now(", "today(", "utcnow(", "open(", "print(", "uuid", "sleep(", "send(", "schedule("):
        assert call not in source, call


# === structure and versions ======================================================================


def test_versions_and_identity_are_reported():
    result = run_analysis(request())
    assert result.orchestrator_version == ORCHESTRATOR_VERSION == "orchestrator-v1"
    assert result.request_id == "req-001" and result.as_of == AS_OF and result.time_zone == TZ
    assert (result.financial.component, result.usage.component, result.monitoring.component) == (
        ComponentName.FINANCIAL,
        ComponentName.USAGE,
        ComponentName.MONITORING,
    )
    assert [result.financial.component_version, result.usage.component_version, result.monitoring.component_version] == [
        "financial-v1",
        "usage-v1",
        "monitoring-v1",
    ]


def test_results_are_frozen():
    result = run_analysis(request())
    for obj in (result, result.financial, result.financial.output, result.financial.output.items[0]):
        with pytest.raises(dataclasses.FrozenInstanceError):
            setattr(obj, dataclasses.fields(obj)[0].name, None)


def test_cross_check_notes():
    only_some_prices = (PriceInput("canva", "110", "MAD", "MONTHLY"), PriceInput("spotify", "65", "MAD", "MONTHLY"))
    result = run_analysis(request(prices=only_some_prices))
    assert result.notes == (N.SUBSCRIPTION_SCHEDULED_WITHOUT_PRICE, N.SUBSCRIPTION_PRICED_WITHOUT_SCHEDULE)
    assert run_analysis(request()).notes == ()
    assert run_analysis(request(monitoring=None, prices=only_some_prices)).notes == ()  # nothing to compare


def test_subscription_and_service_ids_are_not_joined():
    # Usage reports by service_id, Financial/Monitoring by subscription_id; no mapping is invented.
    result = run_analysis(request(usage=usage_input(service_ids=["adobe-cc"])))
    assert [s.service_id for s in result.usage.output.services] == ["adobe-cc", "canva"]
    assert {i.subscription_id for i in result.financial.output.items} == {"adobe", "canva", "figma"}
    assert not hasattr(result, "subscriptions")


def test_component_result_types():
    result = run_analysis(request())
    assert isinstance(result, AnalysisResult) and isinstance(result.financial, ComponentResult)
    assert isinstance(result.usage.output, usage_module.UsageReport)
    assert isinstance(result.monitoring.output, monitoring_module.MonitoringReport)


# === Final contract review (Milestone 4) =========================================================


# --- validation boundaries -----------------------------------------------------------------------

_WEIRD_PRICE_VALUES = [True, 1.5, b"110", [110], {"a": 1}, (1,), {1}, object(), Decimal("sNaN"), Decimal("-0"), "", "١١٠", 10**40]


@pytest.mark.parametrize("field", ["amount", "currency", "billing_cycle"])
@pytest.mark.parametrize("value", _WEIRD_PRICE_VALUES, ids=repr)
def test_any_invalid_raw_price_value_becomes_a_safe_item_error(field, value):
    fields = {"amount": "110", "currency": "MAD", "billing_cycle": "MONTHLY", field: value}
    bad = PriceInput("weird", **fields)
    result = run_analysis(request(prices=prices(bad), usage=None, monitoring=None))  # never raises
    item = next(i for i in result.financial.output.items if i.subscription_id == "weird")
    assert item.result is None
    assert item.error == ComponentError(E.INVALID_PRICE_INPUT, ERROR_DESCRIPTIONS[E.INVALID_PRICE_INPUT], "weird")
    assert result.financial.status is CS.PARTIAL


def test_structural_errors_raise_before_any_component_runs(monkeypatch):
    calls = []
    for module, name in [(financial_module, "monthly_equivalent"), (usage_module, "analyze_usage"), (monitoring_module, "evaluate_monitoring")]:
        monkeypatch.setattr(module, name, lambda *a, _n=name, **k: calls.append(_n))
    for bad in [
        {"request_id": "bad id"},
        {"as_of": date(2026, 11, 29)},  # usage window ends after as_of
        {"prices": prices(PriceInput("canva", "1", "MAD", "MONTHLY"))},  # duplicate
        {"monitoring": monitoring_input(prefs=AlertPreferences("p", "Europe/Paris", (7,), ()))},
    ]:
        with pytest.raises(InvalidAnalysisRequestError):
            run_analysis(request(**bad))
    assert calls == []


# --- structured identification of incomplete Financial totals --------------------------------


def test_regression_incomplete_totals_are_identified_by_structured_fields_only():
    complete = run_analysis(request(usage=None, monitoring=None)).financial
    partial = run_analysis(request(prices=prices(BAD_PRICE), usage=None, monitoring=None)).financial
    unknown_only = run_analysis(
        request(prices=prices(PriceInput("mystery", "10", "MAD", "UNKNOWN")), usage=None, monitoring=None)
    ).financial

    # Complete: no exclusion, even though nothing else is said.
    assert (complete.status, complete.output.failed_items, complete.output.totals_exclude_failed_items) == (CS.SUCCEEDED, 0, False)
    # Partial: the structured flag, count, status and item errors all say so, without any note.
    assert (partial.status, partial.output.failed_items, partial.output.totals_exclude_failed_items) == (CS.PARTIAL, 1, True)
    assert [i.subscription_id for i in partial.output.items if i.error is not None] == ["broken"]
    # A valid price with an unknown cycle is not a failure: it is the analyzer's own excluded_unknown.
    assert (unknown_only.status, unknown_only.output.failed_items, unknown_only.output.totals_exclude_failed_items) == (CS.SUCCEEDED, 0, False)
    assert unknown_only.output.totals.excluded_unknown == 1
    # Invariant across all three.
    for fin in (complete, partial, unknown_only):
        assert fin.output.totals_exclude_failed_items is (fin.output.failed_items > 0)
        assert fin.output.failed_items == len(fin.errors) == sum(i.error is not None for i in fin.output.items)


# --- security boundary -----------------------------------------------------------------------------


def test_coordinator_does_not_claim_authorization():
    claims = ("authoriz", "authentic", "verified", "permission", "consent", "owner")
    for cls in (AnalysisRequest, PriceInput, UsageInput, MonitoringInput, AnalysisResult, ComponentResult, ComponentError):
        for f in dataclasses.fields(cls):
            assert not any(word in f.name.lower() for word in claims), (cls.__name__, f.name)
    for enum in (CS, RS, E, N):
        for member in enum:
            assert not any(word in member.value.lower() for word in claims), member
    for module in (analysis_module, orchestration_schema_module):
        assert "no authentication" in inspect.getdoc(module).replace("**", "").lower() or (
            "no authentication" in (inspect.getdoc(module.AnalysisRequest) or "").replace("**", "").lower()
        )


def test_user_ref_is_not_verified_against_history():
    # Documented: the coordinator trusts user_ref and history as given (backend's job).
    for user in ("user-001", "someone-else"):
        result = run_analysis(request(user_ref=user, prices=None, usage=None))
        assert result.monitoring.status is CS.SUCCEEDED and result.monitoring.output.user_ref == user


def test_public_contract_exports():
    assert "ERROR_DESCRIPTIONS" in analysis_module.__all__
    for name in analysis_module.__all__:
        assert hasattr(analysis_module, name)
    for name in orchestration_schema_module.__all__:
        assert hasattr(orchestration_schema_module, name)
