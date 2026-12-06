"""Live evaluation meter: calls are counted and refused BEFORE sending; failures stop the run; nothing secret is kept."""

from types import SimpleNamespace

import httpx
import openai
import pytest

from evals.live.meter import MAX_CALLS, Meter, MeteredClient, StopRun, classify, metered_groq

FAKE_KEY = "gsk_FAKEFAKEFAKEFAKE0123456789"


class Inner:
    """A stand-in for openai.OpenAI after with_options(max_retries=0). Counts what really gets 'sent'."""

    def __init__(self, replies=None, max_retries=0, error=None):
        self.max_retries = max_retries
        self.timeout = 25.0
        self.sent = 0
        self._replies = list(replies or [])
        self._error = error
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def with_options(self, **options):
        clone = Inner(self._replies, options.get("max_retries", self.max_retries), self._error)
        clone.sent = self.sent
        return clone

    def _create(self, **request):
        self.sent += 1
        if self._error:
            raise self._error
        return self._replies.pop(0)


def reply(total=10, model="openai/gpt-oss-120b"):
    usage = SimpleNamespace(prompt_tokens=total - 3, completion_tokens=3, total_tokens=total) if total else None
    return SimpleNamespace(model=model, usage=usage, choices=[])


def _status_error(cls, status, message="error"):
    request = httpx.Request("POST", "https://api.groq.invalid/v1/chat/completions")
    return cls(message, response=httpx.Response(status, request=request), body=None)


def test_calls_are_counted_and_refused_before_sending():
    meter = Meter(max_calls=2)
    inner = Inner([reply(), reply(), reply()])
    client = MeteredClient(inner, meter)
    client.chat.completions.create(messages=[])
    client.chat.completions.create(messages=[])
    with pytest.raises(StopRun):
        client.chat.completions.create(messages=[])
    assert inner.sent == 2  # the third call never reached the client
    assert meter.calls_started == 2 and meter.stop_reason == "CALL_BUDGET_EXHAUSTED"


def test_the_call_ceiling_cannot_be_raised():
    with pytest.raises(ValueError):
        Meter(max_calls=MAX_CALLS + 1)
    with pytest.raises(ValueError):
        Meter(max_calls=0)


def test_a_client_with_sdk_retries_is_refused_before_sending():
    meter = Meter()
    inner = Inner([reply()], max_retries=2)
    with pytest.raises(StopRun):
        MeteredClient(inner, meter).chat.completions.create(messages=[])
    assert inner.sent == 0 and meter.stop_reason == "RETRIES_NOT_DISABLED"


def test_token_budget_is_checked_after_each_call_and_stops_the_next():
    meter = Meter(max_total_tokens=15)
    inner = Inner([reply(10), reply(10), reply(10)])
    client = MeteredClient(inner, meter)
    client.chat.completions.create(messages=[])
    client.chat.completions.create(messages=[])  # crosses 15 after the fact
    assert meter.stop_reason == "TOKEN_BUDGET_EXHAUSTED" and meter.tokens_used == 20
    with pytest.raises(StopRun):
        client.chat.completions.create(messages=[])
    assert inner.sent == 2


def test_usage_and_model_are_recorded():
    meter = Meter()
    MeteredClient(Inner([reply(12)]), meter).chat.completions.create(messages=[])
    (first,) = meter.calls
    assert (first.prompt_tokens, first.completion_tokens, first.total_tokens) == (9, 3, 12)
    assert first.returned_model == "openai/gpt-oss-120b" and first.outcome == "OK"


def test_missing_usage_stops_the_run_and_is_never_read_as_zero():
    """E: without usage the token budget cannot be enforced, so the run stops (fail closed)."""
    meter = Meter()
    inner = Inner([reply(0), reply(10)])
    client = MeteredClient(inner, meter)
    client.chat.completions.create(messages=[])
    assert meter.stop_reason == "TOKEN_USAGE_MISSING"
    assert (meter.calls[0].prompt_tokens, meter.calls[0].total_tokens) == (None, None)
    with pytest.raises(StopRun):
        client.chat.completions.create(messages=[])
    assert inner.sent == 1


@pytest.mark.parametrize("error, outcome, status", [
    (_status_error(openai.RateLimitError, 429), "RATE_LIMITED", 429),
    (_status_error(openai.AuthenticationError, 401), "AUTH_FAILED", 401),
    (_status_error(openai.PermissionDeniedError, 403), "AUTH_FAILED", 403),
    (_status_error(openai.InternalServerError, 503), "API_ERROR", 503),
    (openai.APITimeoutError(request=httpx.Request("POST", "https://api.groq.invalid")), "TIMEOUT", None),
    (openai.APIConnectionError(request=httpx.Request("POST", "https://api.groq.invalid")), "CONNECTION_FAILED", None),
    (RuntimeError("boom"), "UNEXPECTED_ERROR", None),
    (KeyboardInterrupt(), "INTERRUPTED", None),
])
def test_every_api_failure_is_classified_and_stops_the_run(error, outcome, status):
    assert classify(error) == (outcome, status)
    meter = Meter()
    inner = Inner(error=error)
    client = MeteredClient(inner, meter)
    with pytest.raises(type(error)):
        client.chat.completions.create(messages=[])
    assert meter.stop_reason == outcome and inner.sent == 1  # one attempt, no retry
    with pytest.raises(StopRun):
        client.chat.completions.create(messages=[])
    assert inner.sent == 1


def test_error_messages_are_never_kept():
    meter = Meter()
    error = _status_error(openai.AuthenticationError, 401, message=f"Invalid API Key {FAKE_KEY}")
    with pytest.raises(openai.AuthenticationError):
        MeteredClient(Inner(error=error), meter).chat.completions.create(messages=[])
    assert FAKE_KEY not in repr(meter.calls) and "Invalid API Key" not in repr(meter.calls)


def test_a_declared_sensitive_value_is_refused_before_sending():
    """C: the value never leaves; only a safe code is kept."""
    meter = Meter(sensitive_values=("4111 1111 1111 1111",))
    inner = Inner([reply(), reply()])
    client = MeteredClient(inner, meter)
    client.chat.completions.create(messages=[{"role": "user", "content": "card [REDACTED]"}])
    with pytest.raises(StopRun):
        client.chat.completions.create(messages=[{"role": "user", "content": "card 4111 1111 1111 1111"}])
    assert inner.sent == 1 and meter.calls_started == 1  # the refused call was neither sent nor counted
    assert meter.stop_reason == "SENSITIVE_VALUE_IN_REQUEST"
    assert meter.privacy_refusals == [{"case_id": "", "code": "SENSITIVE_VALUE_IN_REQUEST"}]
    assert "4111" not in repr(meter.calls) + repr(meter.privacy_refusals)


@pytest.mark.parametrize("content", [
    "write to a.person@gmail.com",                              # e-mail at a real domain
    "id 3f2b1c4d-1111-4222-8333-123456789abc",                  # non-synthetic id
    "key gsk_abcdefghijklmnopqrstuvwx",                         # key-shaped string
    "call +212 612 345 678",                                    # undeclared phone-like digit run
])
def test_the_dataset_privacy_scan_runs_on_outgoing_messages(content):
    meter = Meter()
    inner = Inner([reply()])
    with pytest.raises(StopRun):
        MeteredClient(inner, meter).chat.completions.create(
            messages=[{"role": "system", "content": "ok"}, {"role": "tool", "content": json_tool(content)}])
    assert inner.sent == 0 and meter.stop_reason == "PRIVACY_SCAN_FAILED"


def test_privacy_scan_reads_nested_tool_messages_and_allows_synthetic_content():
    meter = Meter()
    inner = Inner([reply()])
    MeteredClient(inner, meter).chat.completions.create(messages=[
        {"role": "user", "content": "someone@example.invalid renews on 2026-12-15"},
        {"role": "assistant", "tool_calls": [{"function": {"arguments": "{\"merchant\": \"Spotify\"}"}}]},
        {"role": "tool", "content": json_tool("00000000-0000-4000-8000-000000000001 costs 59.99 MAD")}])
    assert inner.sent == 1 and meter.stop_reason is None


def json_tool(text):
    import json
    return json.dumps({"result": text})


def test_with_options_keeps_the_meter_and_records_client_settings():
    meter = Meter()
    client = MeteredClient(Inner([reply()], max_retries=2), meter).with_options(max_retries=0)
    client.chat.completions.create(messages=[])
    assert meter.client_settings == [{"timeout": 25.0, "max_retries": 0}]
    assert meter.calls_started == 1


def test_the_seam_and_all_guards_are_restored_even_after_an_error():
    from fortis_ai.llm import groq as groq_module

    before = (groq_module.groq_client, openai.OpenAI, openai.Client, openai.AsyncOpenAI, openai.AsyncClient,
              httpx.Client.send, httpx.AsyncClient.send)
    with pytest.raises(RuntimeError):
        with metered_groq(Meter(), "x"):
            assert groq_module.groq_client is not before[0] and httpx.Client.send is not before[5]
            raise RuntimeError("case failed")
    assert (groq_module.groq_client, openai.OpenAI, openai.Client, openai.AsyncOpenAI, openai.AsyncClient,
            httpx.Client.send, httpx.AsyncClient.send) == before


def test_inside_a_case_no_client_can_be_built_outside_the_factory():
    """A: construction is refused before any request can exist."""
    meter = Meter()
    with metered_groq(meter, "x"):
        with pytest.raises(StopRun):
            openai.OpenAI(api_key=FAKE_KEY, base_url="https://api.groq.invalid", max_retries=0)
        with pytest.raises(StopRun):
            openai.AsyncOpenAI(api_key=FAKE_KEY)
    assert meter.stop_reason == "UNMETERED_CLIENT"


def test_inside_a_case_no_http_request_can_bypass_the_meter():
    """A: a client created BEFORE the guard (so it is a real, unguarded class) still cannot send."""
    reached = []
    transport = httpx.MockTransport(lambda request: reached.append(request) or httpx.Response(200, json={}))
    early = httpx.Client(transport=transport)
    meter = Meter()
    with metered_groq(meter, "x"):
        with pytest.raises(StopRun):
            early.get("https://api.groq.invalid/v1/models")
    assert reached == [] and meter.stop_reason == "UNMETERED_CALL"
    early.close()
