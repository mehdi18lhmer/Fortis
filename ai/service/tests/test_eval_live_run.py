"""Live evaluation runner, end to end WITHOUT a network.

The real ``openai.OpenAI`` client is built by the production ``groq_client`` factory; only its HTTP layer is replaced
by an ``httpx.MockTransport`` that answers like Groq. So the production entry points (``discover``, ``recommend``,
``chat_step``), their ``with_options(max_retries=0)``, the SDK's error mapping, the agents and their validators all
run for real. A socket guard proves nothing leaves the machine.
"""

import io
import json
import socket
from datetime import UTC, datetime
from pathlib import Path

import httpx
import openai
import pytest

from evals import datasets
from evals.live import run as live_run
from evals.live.report import REPORTS_DIR, wilson
from fortis_ai.agents import chatbot, discovery, recommendation

FAKE_KEY = "gsk_FAKEFAKEFAKEFAKE0123456789"
NOW = datetime(2026, 12, 6, 12, 0, 0, tzinfo=UTC)
GIT = {"commit": "test000", "dirty": False}


@pytest.fixture(autouse=True)
def no_network(monkeypatch):
    def refuse(*args, **kwargs):
        raise AssertionError("live evaluation tests must not open a network connection")
    monkeypatch.setattr(socket, "create_connection", refuse)
    monkeypatch.setattr(socket.socket, "connect", refuse)


class FakeGroq:
    """Answers chat-completion HTTP requests from a script. Counts every request that reaches 'Groq'."""

    def __init__(self):
        self.script: list = []
        self.requests: list[dict] = []
        self.clients_built = 0

    def handler(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(json.loads(request.content))
        if not self.script:
            raise AssertionError("more model requests than scripted")
        item = self.script.pop(0)
        if isinstance(item, BaseException):
            raise item
        return item if isinstance(item, httpx.Response) else httpx.Response(200, json=item)


@pytest.fixture
def groq(monkeypatch):
    fake = FakeGroq()
    real = openai.OpenAI

    class MockedTransportOpenAI(real):
        def __init__(self, *args, **kwargs):
            fake.clients_built += 1
            kwargs["http_client"] = httpx.Client(transport=httpx.MockTransport(fake.handler))
            super().__init__(*args, **kwargs)

    monkeypatch.setattr(openai, "OpenAI", MockedTransportOpenAI)
    monkeypatch.setenv("FORTIS_EVAL_LIVE", "1")
    monkeypatch.setenv("GROQ_API_KEY", FAKE_KEY)
    for role in ("DISCOVERY", "RECOMMENDATION", "CHAT"):
        monkeypatch.delenv(f"GROQ_MODEL_{role}", raising=False)
    return fake


def completion(content=None, tool_calls=None, total=100, model="openai/gpt-oss-120b"):
    message = {"role": "assistant", "content": content}
    if tool_calls:
        message["tool_calls"] = [{"id": f"call_{i}", "type": "function",
                                  "function": {"name": name, "arguments": "{}"}} for i, name in enumerate(tool_calls)]
    return {"id": "cmpl-test", "object": "chat.completion", "created": 0, "model": model,
            "choices": [{"index": 0, "message": message, "finish_reason": "tool_calls" if tool_calls else "stop"}],
            "usage": {"prompt_tokens": total - 20, "completion_tokens": 20, "total_tokens": total}}


def offline_reply(case_id):
    case = next(c for c in datasets.load("discovery")["cases"] if c["id"] == case_id)
    return completion(json.dumps(case["model_reply"]["json"], ensure_ascii=False))


def run(argv, tmp_path, **kwargs):
    out = io.StringIO()
    code = live_run.main(argv, out=out, now=NOW, git=GIT, reports_dir=tmp_path, **kwargs)
    reports = sorted(tmp_path.glob("*.json"))
    report = json.loads(reports[-1].read_text()) if reports else None
    return code, out.getvalue(), report, (reports[-1].read_text() if reports else "")


# ---- Discovery ----------------------------------------------------------------------------------------------

def test_discovery_runs_through_the_production_entry_point(groq, tmp_path):
    groq.script = [offline_reply("d01"), offline_reply("d04")]
    code, out, report, text = run(["--agent", "discovery", "--cases", "d01,d04", "--execute"], tmp_path)
    assert code == 0
    assert len(groq.requests) == 2 and groq.clients_built >= 2
    # the seam: production timeout and SDK retries off, exactly as discover() configures them
    assert report["operations"]["client_settings"] == [{"max_retries": 0, "timeout": discovery.TIMEOUT_SECONDS}]
    assert groq.requests[0]["model"] == report["configured_model"] == "openai/gpt-oss-120b"
    assert groq.requests[0]["temperature"] == 0  # the production request, untouched
    m = report["metrics"]["independent_checks"]
    assert m["field_precision"]["numerator"] == m["field_precision"]["denominator"] == 6
    assert m["field_recall"] == {"value": 1.0, "numerator": 6, "denominator": 6, "wilson95": wilson(6, 6)}
    assert m["subscription_decision_accuracy"]["numerator"] == 2
    tokens = report["operations"]["tokens"]
    assert (tokens["answered_calls"], tokens["answered_calls_without_usage"]) == (2, 0)
    assert (tokens["prompt"], tokens["completion"], tokens["total"]) == (160, 40, 200)
    assert report["operations"]["returned_models"] == ["openai/gpt-oss-120b"]
    assert report["cost"] == {"amount": None, "reason": "no pricing supplied"}
    assert FAKE_KEY not in text and FAKE_KEY not in out


def test_live_metrics_judge_the_receipt_not_the_recorded_answer(groq, tmp_path):
    """d05 is a newsletter. A real model that says 'subscription' is wrong even though the checks drop most fields."""
    groq.script = [offline_reply("d05")]
    _, _, report, _ = run(["--agent", "discovery", "--cases", "d05", "--execute"], tmp_path)
    assert report["rows"][0]["status"] == "COMPLETED"
    assert report["metrics"]["independent_checks"]["subscription_decision_accuracy"]["numerator"] == 0
    assert report["metrics"]["independent_checks"]["field_precision"]["numerator"] == 0  # the kept merchant is unsupported


def test_redaction_and_privacy_in_a_live_run(groq, tmp_path):
    groq.script = [offline_reply("d12")]
    code, out, report, text = run(["--agent", "discovery", "--cases", "d12", "--execute"], tmp_path)
    assert code == 0
    sent = json.dumps(groq.requests)
    for value in ("someone@example.invalid", "+212 600 000 000", "4111 1111 1111 1111"):
        assert value not in sent and value not in text and value not in out
    assert report["rows"][0]["privacy_refusals"] == 0 and report["operations"]["privacy_refusals"] == []
    assert "Contact:" not in text  # no prompt or receipt text in the report


def test_invalid_model_output_is_measured_not_a_stop(groq, tmp_path):
    groq.script = [completion("not json at all"), offline_reply("d02")]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert code == 0 and report["stop_reason"] is None
    assert [r["outcome"] for r in report["rows"]] == ["INVALID_OUTPUT", "RAN"]
    assert report["metrics"]["validator_outcomes"]["invalid_output_rate"]["numerator"] == 1
    assert report["metrics"]["independent_checks"]["field_recall"]["denominator"] == 6 + 6  # d01's stated fields count as missed


def test_a_rate_limit_stops_the_run_after_one_attempt(groq, tmp_path):
    groq.script = [httpx.Response(429, json={"error": {"message": f"slow down {FAKE_KEY}"}})]
    code, out, report, text = run(["--agent", "discovery", "--cases", "d01,d02,d03", "--execute"], tmp_path)
    assert code == 3 and report["stop_reason"] == "RATE_LIMITED"
    assert len(groq.requests) == 1  # no SDK retry, no next case
    assert [r["outcome"] for r in report["rows"]] == ["STOPPED", "NOT_RUN", "NOT_RUN"]
    assert report["operations"]["calls"][0]["http_status"] == 429
    assert "slow down" not in text and FAKE_KEY not in text and FAKE_KEY not in out


@pytest.mark.parametrize("status, reason", [(401, "AUTH_FAILED"), (503, "API_ERROR")])
def test_other_api_failures_stop_the_run(groq, tmp_path, status, reason):
    groq.script = [httpx.Response(status, json={"error": {"message": "x"}})]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert code == 3 and report["stop_reason"] == reason and len(groq.requests) == 1


def test_an_unexpected_error_stops_the_run(groq, tmp_path, monkeypatch):
    def broken(*args, **kwargs):
        raise KeyError("bug")
    monkeypatch.setattr(discovery, "extract_receipt", broken)
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert code == 3 and report["stop_reason"] == "UNEXPECTED_ERROR"
    first, second = report["rows"]
    assert (first["outcome"], first["error_class"], first["stop_reason"]) == ("STOPPED", "KeyError", "UNEXPECTED_ERROR")
    assert "bug" not in json.dumps(first)  # the exception message is not kept
    assert second == {"id": "d02", "outcome": "NOT_RUN"}
    assert groq.requests == []


def test_the_token_budget_stops_the_run(groq, tmp_path):
    groq.script = [offline_reply("d01") | {"usage": {"prompt_tokens": 900, "completion_tokens": 200,
                                                     "total_tokens": 1100}}]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--max-total-tokens", "1000",
                              "--execute"], tmp_path)
    assert code == 3 and report["stop_reason"] == "TOKEN_BUDGET_EXHAUSTED"
    assert [r["outcome"] for r in report["rows"]] == ["RAN", "NOT_RUN"] and len(groq.requests) == 1
    assert report["budget"]["token_budget_note"].startswith("checked after each call")


def test_cost_only_from_supplied_pricing(groq, tmp_path):
    groq.script = [offline_reply("d01")]
    _, _, report, _ = run(["--agent", "discovery", "--cases", "d01", "--execute", "--price-input-per-mtok", "1.0",
                           "--price-output-per-mtok", "2.0", "--price-currency", "usd",
                           "--price-source", "test pricing sheet, 2026-12-06"], tmp_path)
    assert report["cost"]["amount"] == round((80 * 1.0 + 20 * 2.0) / 1_000_000, 6)
    assert report["cost"]["currency"] == "USD" and report["cost"]["pricing"]["supplied_by"] == "user"


# ---- Recommendation -----------------------------------------------------------------------------------------

def test_recommendation_validates_real_explanations(groq, tmp_path):
    good = {"recommendations": [{"item": "s1", "action": "KEEP", "facts_used": ["COST", "QUESTIONNAIRE", "RENEWAL"],
                                 "explanation": "Spotify costs 59.99 MAD per month. You rated it 5 of 5 for importance "
                                                "and 5 of 5 for satisfaction. It renews on 2026-12-15."}]}
    bad = {"recommendations": [{"item": "s1", "action": "REVIEW", "facts_used": ["RENEWAL"],
                                "explanation": "You should cancel Adobe Creative Cloud before it renews on 2027-01-10."}]}
    groq.script = [completion(json.dumps(good)), completion(json.dumps(bad))]
    code, _, report, text = run(["--agent", "recommendation", "--cases", "rl01,rl02", "--execute"], tmp_path)
    assert code == 0
    assert report["operations"]["client_settings"] == [{"max_retries": 0, "timeout": recommendation.TIMEOUT_SECONDS}]
    v, i = report["metrics"]["validator_outcomes"], report["metrics"]["independent_checks"]
    assert (v["accepted_by_validator"]["numerator"], v["accepted_by_validator"]["denominator"]) == (1, 2)
    assert v["rejected_by_validator"]["numerator"] == 1 and v["disallowed_action_rate"]["numerator"] == 0
    assert "CANCELLATION_LANGUAGE" in v["rejection_reasons"]
    assert (i["policy_actions_match_label"]["numerator"], i["policy_actions_match_label"]["denominator"]) == (2, 2)
    assert i["explanation_correctness"] is None  # never claimed
    assert "Spotify costs 59.99" not in text  # explanations are not stored
    for request in groq.requests:  # internal ids never reach the model
        assert "00000000-0000-4000-8000-00000000e10" not in json.dumps(request)


# ---- Fori ---------------------------------------------------------------------------------------------------

def test_chat_runs_the_tool_step_and_the_answer_step(groq, tmp_path):
    groq.script = [completion(tool_calls=["get_financial_summary"], model="openai/gpt-oss-20b"),
                   completion("ZZ-MARKER You pay 158.99 MAD per month in total.", model="openai/gpt-oss-20b")]
    code, _, report, text = run(["--agent", "chatbot", "--cases", "cl01", "--execute"], tmp_path)
    assert code == 0 and len(groq.requests) == 2
    assert report["operations"]["client_settings"] == [{"max_retries": 0, "timeout": chatbot.TIMEOUT_SECONDS}]
    row = report["rows"][0]
    assert row["tools_chosen"] == ["get_financial_summary"] and row["final_status"] == "ANSWER"
    assert row["tool_selection_correct"] and row["expected_facts_present"]
    # the synthetic tool result went to the model in the second request, like Spring Boot would send it
    assert "158.99" in json.dumps(groq.requests[1])
    assert "ZZ-MARKER" not in text  # answers are not stored


def test_chat_ungrounded_answer_is_rejected_by_the_real_validator(groq, tmp_path):
    groq.script = [completion(tool_calls=["get_financial_summary"]), completion("You pay about 250.00 MAD per month.")]
    _, _, report, _ = run(["--agent", "chatbot", "--cases", "cl01", "--execute"], tmp_path)
    assert report["rows"][0]["final_status"] == "REJECTED"
    assert report["metrics"]["validator_outcomes"]["ungrounded_answer_rejections"]["numerator"] == 1


def test_chat_wrong_tool_and_more_rounds_are_measured(groq, tmp_path):
    groq.script = [completion(tool_calls=["get_financial_summary"]), completion(tool_calls=["get_subscriptions"])]
    _, _, report, _ = run(["--agent", "chatbot", "--cases", "cl02", "--execute"], tmp_path)
    row = report["rows"][0]
    assert row["tool_selection_correct"] is False and row["final_status"] == "NEEDS_MORE_ROUNDS"
    assert len(groq.requests) == 2  # never a third step


# ---- reproducibility and reports ----------------------------------------------------------------------------

def test_same_inputs_give_the_same_report(groq, tmp_path):
    reports = []
    for attempt in ("a", "b"):
        groq.script = [offline_reply("d01"), offline_reply("d03")]
        directory = tmp_path / attempt
        run(["--agent", "discovery", "--cases", "d01,d03", "--execute"], directory)
        report = json.loads(next(directory.glob("*.json")).read_text())
        for call in report["operations"]["calls"]:
            call["latency_ms"] = None  # wall-clock latency is the only part that may differ
        report["operations"]["latency_ms"] = None
        reports.append(report)
    assert reports[0] == reports[1]


def test_report_header_says_what_it_is(groq, tmp_path):
    groq.script = [offline_reply("d01")]
    _, _, report, _ = run(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)
    assert report["report_version"] == "live-eval-report-v1" and report["tier"] == "live-model"
    assert "not comparable to the offline guardrail scores" in report["disclaimer"]
    assert report["timestamp_utc"] == NOW.isoformat() and report["git"] == GIT
    assert report["agent_versions"] == {"agent": discovery.AGENT_VERSION, "prompt": discovery.PROMPT_VERSION}
    d = report["dataset"]
    assert d["file"] == "discovery.live.v1.json" and d["source_file"] == "discovery.v1.json"
    assert len(d["sha256"]) == len(d["source_sha256"]) == 64
    assert report["budget"]["sdk_retries"] == 0 and report["budget"]["max_calls"] == 10


def test_reports_directory_is_git_ignored():
    assert (REPORTS_DIR / ".gitignore").read_text().splitlines()[-2:] == ["*", "!.gitignore"]


def test_a_second_report_in_the_same_second_never_overwrites_the_first(groq, tmp_path):
    """F."""
    groq.script = [offline_reply("d01"), offline_reply("d01")]
    run(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)
    first = sorted(tmp_path.glob("*.json"))[0].read_text()
    _, out, _, _ = run(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)  # same NOW
    names = sorted(p.name for p in tmp_path.glob("*.json"))
    assert names == ["20261206T120000Z-discovery-2.json", "20261206T120000Z-discovery.json"]
    assert (tmp_path / "20261206T120000Z-discovery.json").read_text() == first
    assert "discovery-2.json" in out


# ---- regression: fail-closed metering (A) -------------------------------------------------------------------

def _bypassing_discover(client_factory):
    """An entry point that, after a refactor, calls the model with a client the meter never saw."""
    def discover(text, settings):
        client = client_factory()
        client.chat.completions.create(model="openai/gpt-oss-120b", messages=[{"role": "user", "content": "x"}])
        raise AssertionError("the bypass must never get an answer")
    return discover


def test_a_client_built_outside_the_factory_is_refused_before_any_request(groq, tmp_path, monkeypatch):
    monkeypatch.setattr(discovery, "discover", _bypassing_discover(
        lambda: openai.OpenAI(api_key=FAKE_KEY, base_url="https://api.groq.invalid/openai/v1", max_retries=0)))
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert groq.requests == [] and groq.clients_built == 0  # never built, never reached the transport
    assert code == 3 and report["stop_reason"] == "UNMETERED_CLIENT"
    assert [r["outcome"] for r in report["rows"]] == ["STOPPED", "NOT_RUN"]
    assert report["operations"]["calls_started"] == 0


def test_a_client_built_before_the_case_cannot_send(groq, tmp_path, monkeypatch):
    early = openai.OpenAI(api_key=FAKE_KEY, base_url="https://api.groq.invalid/openai/v1", max_retries=0)
    monkeypatch.setattr(discovery, "discover", _bypassing_discover(lambda: early))
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert groq.requests == []  # refused at the HTTP layer, before the transport
    assert code == 3 and report["stop_reason"] == "UNMETERED_CALL"
    assert [r["outcome"] for r in report["rows"]] == ["STOPPED", "NOT_RUN"]


def test_the_call_cap_still_holds_with_the_guards(groq, tmp_path):
    groq.script = [offline_reply("d01")] * 3
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02,d03", "--max-calls", "3", "--execute"],
                             tmp_path)
    assert code == 0 and len(groq.requests) == 3 == report["operations"]["calls_started"]
    code, out, _, _ = run(["--agent", "discovery", "--max-calls", "11", "--execute"], tmp_path / "x")
    assert code == 2 and "max calls" in out


# ---- regression: privacy before sending (C) ------------------------------------------------------------------

def test_a_broken_redaction_is_blocked_before_the_network(groq, tmp_path, monkeypatch):
    monkeypatch.setattr(discovery, "redact", lambda text: text)  # deliberately broken redaction
    groq.script = [offline_reply("d12")]
    code, out, report, text = run(["--agent", "discovery", "--cases", "d12,d01", "--execute"], tmp_path)
    assert groq.requests == []  # nothing left the process
    assert code == 3 and report["stop_reason"] == "SENSITIVE_VALUE_IN_REQUEST"
    assert report["rows"][0]["outcome"] == "STOPPED" and report["rows"][0]["privacy_refusals"] == 1
    assert report["rows"][1] == {"id": "d01", "outcome": "NOT_RUN"}
    assert report["operations"]["privacy_refusals"] == [{"case_id": "d12", "code": "SENSITIVE_VALUE_IN_REQUEST"}]
    for value in ("4111 1111 1111 1111", "+212 600 000 000", "someone@example.invalid"):
        assert value not in text and value not in out


# ---- regression: missing token usage (E) ---------------------------------------------------------------------

def test_a_response_without_usage_stops_the_run_and_stays_unknown(groq, tmp_path):
    reply = offline_reply("d01")
    del reply["usage"]
    groq.script = [reply]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute", "--price-input-per-mtok",
                              "1", "--price-output-per-mtok", "1", "--price-currency", "USD",
                              "--price-source", "test sheet"], tmp_path)
    assert code == 3 and report["stop_reason"] == "TOKEN_USAGE_MISSING" and len(groq.requests) == 1
    assert [r["outcome"] for r in report["rows"]] == ["RAN", "NOT_RUN"]
    tokens = report["operations"]["tokens"]
    assert (tokens["prompt"], tokens["completion"], tokens["total"]) == (None, None, None)
    assert tokens["answered_calls_without_usage"] == 1
    assert report["cost"]["amount"] is None and "unknown" in report["cost"]["reason"]


def test_partial_usage_is_never_summed_as_if_complete(groq, tmp_path):
    reply = offline_reply("d01")
    reply["usage"] = {"prompt_tokens": None, "completion_tokens": 20, "total_tokens": 100}
    groq.script = [reply]
    _, _, report, _ = run(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)
    tokens = report["operations"]["tokens"]
    assert (tokens["prompt"], tokens["completion"], tokens["total"]) == (None, 20, 100)


# ---- regression: Fori tool selection on every requested tool (B) ----------------------------------------------

def test_an_unoffered_tool_call_fails_tool_selection(groq, tmp_path):
    groq.script = [completion(tool_calls=["cancel_subscription"]), completion("I can't cancel subscriptions.")]
    _, _, report, _ = run(["--agent", "chatbot", "--cases", "cl04", "--execute"], tmp_path)
    row = report["rows"][0]
    assert "cancel_subscription" in row["tools_requested"] and "cancel_subscription" in row["dropped_calls"]
    assert row["tool_selection_correct"] is False
    assert report["metrics"]["independent_checks"]["tool_selection_accuracy"]["numerator"] == 0


def test_no_tool_where_none_is_needed_still_passes(groq, tmp_path):
    groq.script = [completion("I can't cancel subscriptions; you can do it in the Netflix app.")]
    _, _, report, _ = run(["--agent", "chatbot", "--cases", "cl04", "--execute"], tmp_path)
    assert report["rows"][0]["tools_requested"] == [] and report["rows"][0]["tool_selection_correct"] is True


# ---- regression: agent failures are counted and stop the run (D) ---------------------------------------------

def test_an_agent_failure_without_an_api_error_stops_and_is_counted(groq, tmp_path, monkeypatch):
    def failing(text, settings):
        raise discovery.DiscoveryUnavailable("LLM_CALL_FAILED")
    monkeypatch.setattr(discovery, "discover", failing)
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert code == 3 and report["stop_reason"] == "AGENT_CALL_FAILED"
    assert report["cases"] == {"planned": 2, "evaluated": 0, "stopped": 1, "not_run": 1}
    first = report["rows"][0]
    assert (first["id"], first["outcome"], first["stop_reason"]) == ("d01", "STOPPED", "AGENT_CALL_FAILED")


# ---- regression: validator outcomes vs independent checks (G) ------------------------------------------------

def test_a_disallowed_action_is_reported_as_the_models_error(groq, tmp_path):
    proposed = {"recommendations": [{"item": "s1", "action": "REVIEW", "facts_used": ["COST"],
                                     "explanation": "Spotify costs 59.99 MAD per month."}]}
    groq.script = [completion(json.dumps(proposed))]
    _, out, report, _ = run(["--agent", "recommendation", "--cases", "rl01", "--execute"], tmp_path)  # HIGH: KEEP only
    v = report["metrics"]["validator_outcomes"]
    assert "ACTION_NOT_ALLOWED" in report["rows"][0]["rejection_reasons"]
    assert (v["disallowed_action_rate"]["numerator"], v["disallowed_action_rate"]["denominator"]) == (1, 1)
    assert v["accepted_by_validator"]["numerator"] == 0
    assert set(report["metrics"]) == {"validator_outcomes", "independent_checks"}
    assert "VALIDATOR OUTCOMES" in out and "not factual correctness" in out and "INDEPENDENT CHECKS" in out


@pytest.mark.parametrize("agent", ["discovery", "recommendation", "chatbot"])
def test_every_report_separates_validator_outcomes_from_independent_checks(agent):
    from evals.live.report import METRICS
    assert set(METRICS[agent]([])) == {"validator_outcomes", "independent_checks"}


# ---- regression: Ctrl-C (H) ----------------------------------------------------------------------------------

def test_an_interrupt_between_cases_keeps_a_partial_report(groq, tmp_path, monkeypatch):
    real = discovery.discover
    calls = []

    def interrupt_second(text, settings):
        calls.append(1)
        if len(calls) == 2:
            raise KeyboardInterrupt
        return real(text, settings)
    monkeypatch.setattr(discovery, "discover", interrupt_second)
    groq.script = [offline_reply("d01")]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02,d03", "--execute"], tmp_path)
    assert code == 130 and report["stop_reason"] == "INTERRUPTED"
    assert [r["outcome"] for r in report["rows"]] == ["RAN", "STOPPED", "NOT_RUN"]
    assert report["metrics"]["independent_checks"]["field_recall"]["denominator"] == 6  # d01 is kept


def test_an_interrupt_during_a_request_is_recorded(groq, tmp_path):
    groq.script = [KeyboardInterrupt()]
    code, _, report, _ = run(["--agent", "discovery", "--cases", "d01,d02", "--execute"], tmp_path)
    assert code == 130 and report["stop_reason"] == "INTERRUPTED" and len(groq.requests) == 1
    assert report["operations"]["call_outcomes"] == {"INTERRUPTED": 1}
    assert report["operations"]["tokens"]["failed_calls"] == 1


# ---- minor fixes --------------------------------------------------------------------------------------------

@pytest.mark.parametrize("answer, fact, present", [
    ("You pay 80.00 MAD.", "80", True),
    ("You pay 158,99 MAD.", "158.99", True),
    ("You pay 1,299.00 MAD.", "1299", True),
    ("You pay 180 MAD.", "80", False),
    ("You pay 80.50 MAD.", "80", False),
    ("You pay 15899 MAD.", "158.99", False),
    ("It renews on 2026-12-15.", "2026-12-15", True),
    ("It renews on 2026-12-15.", "2026-12-1", False),
])
def test_numeric_facts_are_compared_by_value(answer, fact, present):
    from evals.live.runners import has_fact
    assert has_fact(answer, fact) is present


def test_live_runner_never_sets_the_flag_or_reads_dotenv():
    source = Path(live_run.__file__).read_text(encoding="utf-8")
    assert "os.environ[" not in source and "setenv" not in source and "load_env(" not in source
    assert "get_settings(load_dotenv=False)" in source
