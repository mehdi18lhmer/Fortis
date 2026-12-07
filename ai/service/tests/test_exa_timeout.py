"""Exa requests have a short timeout, and the research time budget counts it (ADR 0014 §2).

exa-py waits up to 600 s per request by default: one slow search could outlast the price lookup's 120 s budget and
the backend's 150 s timeout. No test here touches the network: ``requests`` is replaced by a recorder.
"""

from __future__ import annotations

import json
from types import SimpleNamespace

import pytest

from fortis_ai.agents.deadline import Deadline, DeadlineExceeded
from fortis_ai.agents.research import run_research
from fortis_ai.config import Settings
from fortis_ai.tools import web_search
from fortis_ai.tools.searxng import SearxngSearchTools
from fortis_ai.tools.web_search import EXA_TIMEOUT_SECONDS, ExaSearchTools, exa_client, search_tools

exa_py = pytest.importorskip("exa_py")

EXA_SETTINGS = Settings(groq_api_key=None, exa_api_key="test-key-not-real", models={}, search_provider="exa")


def search_call(call_id: str = "c1") -> SimpleNamespace:
    return SimpleNamespace(id=call_id, type="function", function=SimpleNamespace(
        name="web_search", arguments=json.dumps({"query": "q", "objective": "o"})))


# ---- the client ---------------------------------------------------------------------------------------

def test_the_exa_client_times_out_after_ten_seconds_not_the_sdk_default():
    assert exa_py.api.DEFAULT_REQUEST_TIMEOUT > 120  # why this matters: the SDK default outlasts the budget
    assert EXA_TIMEOUT_SECONDS == 10.0
    assert exa_client(EXA_SETTINGS).timeout == 10.0


def test_the_exa_tools_report_their_timeout_to_the_budget():
    tools = search_tools(EXA_SETTINGS)
    assert isinstance(tools, ExaSearchTools)
    assert tools.timeout_seconds == 10.0


def test_the_exa_tool_path_sends_the_timeout_with_every_request(monkeypatch):
    """The tool helper Fortis uses (exa.openai.handle_tool_calls) must pass the client's timeout to HTTP."""
    import requests

    seen: list[tuple[str, object]] = []

    def recorder(method: str):
        def send(*args, **kwargs):
            seen.append((method, kwargs.get("timeout")))
            raise requests.exceptions.ConnectionError("no network in tests")
        return send

    monkeypatch.setattr(requests, "post", recorder("post"))
    monkeypatch.setattr(requests, "get", recorder("get"))
    monkeypatch.setattr(requests.sessions.Session, "request",
                        lambda self, method, url, **kwargs: recorder(method.lower())(**kwargs))

    tools = search_tools(EXA_SETTINGS)
    replies = tools.handle_tool_calls(SimpleNamespace(content="", tool_calls=[search_call()]))

    assert seen == [("post", 10.0)]
    # A failed search reaches the model as an error text, never as an exception or an empty answer.
    assert len(replies) == 1 and str(replies[0]["content"]).startswith("Error")


def test_a_client_without_a_usable_timeout_is_counted_at_the_default():
    fake = SimpleNamespace(openai=SimpleNamespace(web_search=dict, get_contents=dict), timeout=None)
    assert ExaSearchTools(fake).timeout_seconds == EXA_TIMEOUT_SECONDS
    fake.timeout = 4.5
    assert ExaSearchTools(fake).timeout_seconds == 4.5


# ---- the research budget counts it ------------------------------------------------------------------

class Clock:
    now = 0.0

    def __call__(self) -> float:
        return self.now


class FakeExa:
    """Same shape as exa_py.Exa for the tool helpers, with the client timeout Fortis sets."""

    timeout = EXA_TIMEOUT_SECONDS

    def __init__(self):
        self.searched = 0
        self.openai = SimpleNamespace(web_search=lambda: {"type": "function", "function": {"name": "web_search"}},
                                      get_contents=lambda: {"type": "function", "function": {"name": "get_contents"}},
                                      handle_tool_calls=self._handle)

    def _handle(self, message, tools):
        self.searched += len(message.tool_calls)
        return [{"role": "tool", "tool_call_id": c.id, "content": "Title: Plans\nURL: https://provider.example/p"}
                for c in message.tool_calls]


def groq_with_two_searches():
    tool_turn = SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(
        content=None, tool_calls=[search_call("c1"), search_call("c2")]))])
    answer = SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="done", tool_calls=None))])
    replies = [tool_turn, answer]
    return SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=lambda **r: replies.pop(0))))


def test_a_round_of_exa_searches_needs_ten_seconds_per_search():
    exa = FakeExa()
    with pytest.raises(DeadlineExceeded):  # 2 searches x 10 s = 20 s needed, 15 s left
        run_research("q", client=groq_with_two_searches(), tools=ExaSearchTools(exa), model="m",
                     deadline=Deadline(15, clock=Clock()))
    assert exa.searched == 0  # nothing was sent to Exa

    exa = FakeExa()
    answer = run_research("q", client=groq_with_two_searches(), tools=ExaSearchTools(exa), model="m",
                          deadline=Deadline(25, clock=Clock()))
    assert exa.searched == 2 and answer.text == "done"


# ---- SearXNG keeps its behaviour --------------------------------------------------------------------

def test_searxng_is_still_the_default_with_its_ten_second_timeout():
    tools = search_tools(Settings(groq_api_key=None, exa_api_key=None, models={}))
    assert isinstance(tools, SearxngSearchTools)
    assert tools.timeout_seconds == 10.0
    assert web_search.EXA_TIMEOUT_SECONDS == tools.timeout_seconds  # one per-request budget for both providers
