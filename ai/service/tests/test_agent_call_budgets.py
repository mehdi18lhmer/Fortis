"""Call budgets: each agent's Groq timeout and retries fit inside the backend's HTTP read timeout for its endpoint.

The backend gives up after its read timeout (Discovery 30 s, a chat step 20 s) and then retries the job (Discovery) or
shows a fallback answer (chat). With the OpenAI SDK's default of 2 retries, Python could keep calling Groq for three
full timeouts after the backend stopped waiting. These tests use the REAL production entry points, the real
``groq_client()`` and the real OpenAI SDK; only the network is replaced (an ``httpx`` mock transport). No key, no call.

The SDK's ``timeout`` applies to each phase of a request (connect, each read, write), not to the whole request, so a
budget here is a limit per attempt, not an end-to-end deadline (ai/service/README.md "Call budgets").
"""

from __future__ import annotations

import json
import re
from datetime import date
from pathlib import Path

import pytest

openai = pytest.importorskip("openai")
httpx = pytest.importorskip("httpx")

from fortis_ai.agents import chatbot, discovery, price_lookup, recommendation  # noqa: E402
from fortis_ai.config import Settings  # noqa: E402

SETTINGS = Settings(groq_api_key="test-key-not-real", exa_api_key=None,
                    models={"discovery": "m-discovery", "chat": "m-chat", "research": "m-research",
                            "recommendation": "m-recommendation"})
RECEIPT = "Synthetic receipt - Canva\nPlan: Canva Pro (monthly)\nTotal paid: 110.00 MAD\nNext renewal: 2026-12-21\n"
QUESTION = [{"role": "user", "content": "When does my Canva subscription renew?"}]

BACKEND = Path(__file__).resolve().parents[3] / "backend" / "core" / "src" / "main"
MARGIN_SECONDS = 5.0  # room for connecting, our own validation and the response's way back


# ---- a real OpenAI client whose network is a recorder ----------------------------------------------

class Network:
    """Answers every HTTP request the SDK sends, and records it (timeouts included)."""

    def __init__(self, answer):
        self.answer = answer  # an httpx.Response, or an exception class to raise
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        if isinstance(self.answer, type) and issubclass(self.answer, Exception):
            raise self.answer("simulated", request=request)
        return self.answer

    def timeouts(self) -> list[dict]:
        return [r.extensions["timeout"] for r in self.requests]

    def bodies(self) -> list[dict]:
        return [json.loads(r.content) for r in self.requests]


@pytest.fixture
def network(monkeypatch):
    """Patch ``openai.OpenAI`` (what ``groq_client()`` builds) so every client it makes uses ``Network``."""
    real = openai.OpenAI
    holder: dict[str, Network] = {}

    def use(answer) -> Network:
        holder["net"] = Network(answer)
        return holder["net"]

    def build(**kwargs):
        return real(**kwargs, http_client=httpx.Client(transport=httpx.MockTransport(holder["net"])))

    monkeypatch.setattr(openai, "OpenAI", build)
    return use


def completion(content: str) -> httpx.Response:
    return httpx.Response(200, json={
        "id": "synthetic", "object": "chat.completion", "created": 0, "model": "m",
        "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": content}}]})


# ---- Discovery: 25 s, one attempt -------------------------------------------------------------------

def test_discovery_sends_one_request_with_a_25_second_timeout(network):
    net = network(completion(json.dumps({"is_subscription_receipt": False})))
    result = discovery.discover(RECEIPT, SETTINGS)
    assert result.status == "ABSTAINED"
    assert len(net.requests) == 1
    assert net.timeouts() == [{"connect": 25.0, "read": 25.0, "write": 25.0, "pool": 25.0}]


@pytest.mark.parametrize("answer", [httpx.ReadTimeout, httpx.ConnectTimeout, httpx.Response(429, json={}),
                                    httpx.Response(503, json={})])
def test_a_failed_discovery_call_is_not_retried_and_keeps_its_error_code(network, answer):
    net = network(answer)
    with pytest.raises(discovery.DiscoveryUnavailable) as raised:
        discovery.discover(RECEIPT, SETTINGS)
    assert raised.value.code == "LLM_CALL_FAILED"  # unchanged: the backend's worker retries it later
    assert len(net.requests) == 1  # the SDK default would have sent 3


def test_the_discovery_request_itself_is_unchanged(network):
    net = network(completion(json.dumps({"is_subscription_receipt": False})))
    discovery.discover(RECEIPT, SETTINGS)
    body = net.bodies()[0]
    assert body["model"] == "m-discovery" and body["temperature"] == 0 and body["reasoning_effort"] == "low"
    assert body["max_completion_tokens"] == 2048
    assert body["response_format"]["json_schema"]["schema"] == discovery.RESPONSE_SCHEMA
    assert body["messages"][0]["content"] == discovery.SYSTEM_PROMPT


# ---- Fori chat step: 15 s, one attempt --------------------------------------------------------------

def test_a_chat_step_sends_one_request_with_a_15_second_timeout(network):
    net = network(completion("I can't see a renewal date for Canva yet."))
    step = chatbot.chat_step(QUESTION, (), [], SETTINGS)
    assert step.status == "ANSWER"
    assert len(net.requests) == 1
    assert net.timeouts() == [{"connect": 15.0, "read": 15.0, "write": 15.0, "pool": 15.0}]


@pytest.mark.parametrize("answer", [httpx.ReadTimeout, httpx.ConnectTimeout, httpx.Response(503, json={})])
def test_a_failed_chat_step_is_not_retried_and_keeps_its_error_code(network, answer):
    net = network(answer)
    with pytest.raises(chatbot.ChatUnavailable) as raised:
        chatbot.chat_step(QUESTION, (), [], SETTINGS)
    assert raised.value.code == "LLM_CALL_FAILED"  # unchanged: the backend shows its fallback answer
    assert len(net.requests) == 1


def test_a_short_rate_limit_is_retried_once_after_groqs_retry_after(network, monkeypatch):
    # Groq's per-minute token limit frees up within seconds: one wait (capped at 4 s) and one retry, never the
    # SDK's retries (they stay off). A second 429 is LLM_RATE_LIMITED and the backend shows its fallback.
    waits = []
    monkeypatch.setattr(chatbot.time, "sleep", waits.append)
    net = network(httpx.Response(429, headers={"retry-after": "2"}, json={}))
    with pytest.raises(chatbot.ChatUnavailable) as raised:
        chatbot.chat_step(QUESTION, (), [], SETTINGS)
    assert raised.value.code == "LLM_RATE_LIMITED"
    assert len(net.requests) == 2 and waits == [2.0]


def test_a_long_rate_limit_is_not_waited_for(network, monkeypatch):
    waits = []
    monkeypatch.setattr(chatbot.time, "sleep", waits.append)
    net = network(httpx.Response(429, headers={"retry-after": "40"}, json={}))
    with pytest.raises(chatbot.ChatUnavailable) as raised:
        chatbot.chat_step(QUESTION, (), [], SETTINGS)
    assert raised.value.code == "LLM_RATE_LIMITED"
    assert len(net.requests) == 1 and waits == []


def test_the_chat_request_itself_is_unchanged(network):
    net = network(completion("I can't see a renewal date for Canva yet."))
    chatbot.chat_step(QUESTION, (), [], SETTINGS)
    body = net.bodies()[0]
    assert body["model"] == "m-chat" and body["temperature"] == 0.2 and body["reasoning_effort"] == "low"
    assert body["max_completion_tokens"] == 1024
    assert body["messages"][0]["content"] == chatbot.SYSTEM_PROMPT


# ---- Research and Recommendation keep their budgets -------------------------------------------------

def test_research_and_recommendation_clients_are_unchanged(network, monkeypatch):
    network(completion("{}"))
    seen = {}

    def capture(name):
        def fake(*args, **kwargs):
            seen[name] = kwargs["client"]
            raise RuntimeError("stop here: only the client is under test")
        return fake

    monkeypatch.setattr(recommendation, "generate", capture("recommendation"))
    monkeypatch.setattr(price_lookup, "lookup_prices", capture("research"))  # SearXNG tools: built, never called
    with pytest.raises(RuntimeError):
        recommendation.recommend([object()], date(2026, 12, 6), SETTINGS)
    with pytest.raises(RuntimeError):
        price_lookup.lookup("netflix", None, "MA", SETTINGS)
    assert (seen["recommendation"].timeout, seen["recommendation"].max_retries) == (25.0, 0)
    assert (seen["research"].timeout, seen["research"].max_retries) == (40.0, 0)


# ---- the budgets fit inside the backend's read timeouts (read from the backend, never changed) -------

def _iso_seconds(value: str) -> float:
    match = re.fullmatch(r"PT(?:(\d+)M)?(\d+(?:\.\d+)?)S", value.strip())
    assert match, f"unexpected duration {value!r}"
    return int(match.group(1) or 0) * 60 + float(match.group(2))


def _property(name: str) -> float:
    text = (BACKEND / "resources" / "application.properties").read_text(encoding="utf-8")
    match = re.search(rf"^{re.escape(name)}=(\S+)\s*$", text, re.MULTILINE)
    assert match, f"{name} is not set in application.properties"
    return _iso_seconds(match.group(1))


def _client_reads(java_file: str, name: str) -> bool:
    return "${" + name + ":" in (BACKEND / "java" / "com" / "fortis" / java_file).read_text(encoding="utf-8")


@pytest.mark.parametrize(("agent", "java_client", "backend_property"), [
    (discovery, "discovery/HttpDiscoveryClient.java", "fortis.ai.timeout"),
    (chatbot, "chat/HttpChatClient.java", "fortis.chat.step-timeout"),
    (recommendation, "recommendations/HttpRecommendationAgentClient.java", "fortis.recommendation.agent.timeout"),
])
def test_one_attempt_fits_inside_the_backend_read_timeout(agent, java_client, backend_property):
    assert _client_reads(java_client, backend_property), f"{java_client} no longer reads {backend_property}"
    backend_seconds = _property(backend_property)
    attempts = 1  # max_retries=0, checked above against the real SDK
    assert agent.TIMEOUT_SECONDS * attempts + MARGIN_SECONDS <= backend_seconds, (
        f"{agent.__name__}: {agent.TIMEOUT_SECONDS} s does not fit in the backend's {backend_seconds} s")
