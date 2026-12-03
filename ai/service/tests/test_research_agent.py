"""Research Agent loop and the Exa search provider. Fake Groq/Exa clients: no network, no real keys."""

from __future__ import annotations

import json
from types import SimpleNamespace

import pytest

from fortis_ai.agents.research import run_research, system_prompt
from fortis_ai.tools.web_search import SEARCH_GUIDANCE, ExaSearchTools


def tool_call(call_id: str, name: str, arguments: dict) -> SimpleNamespace:
    return SimpleNamespace(id=call_id, type="function", function=SimpleNamespace(name=name, arguments=json.dumps(arguments)))


def reply(content: str | None = None, tool_calls: list | None = None) -> SimpleNamespace:
    message = SimpleNamespace(content=content, tool_calls=tool_calls, reasoning="private chain of thought")
    return SimpleNamespace(choices=[SimpleNamespace(message=message)])


class FakeGroq:
    def __init__(self, replies):
        self.replies = list(replies)
        self.requests = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **request):
        self.requests.append(json.loads(json.dumps(request, default=dict)))
        return self.replies.pop(0)


class FakeExa:
    """Stands in for exa_py.Exa: same ``openai`` namespace shape, canned tool output."""

    def __init__(self):
        self.handled = []
        self.openai = SimpleNamespace(
            web_search=lambda: {"type": "function", "function": {"name": "web_search"}},
            get_contents=lambda: {"type": "function", "function": {"name": "get_contents"}},
            handle_tool_calls=self._handle,
        )

    def _handle(self, message, tools):
        self.handled.append(message)
        return [{"role": "tool", "tool_call_id": call.id, "content": "Title: Plans\nURL: https://provider.example/plans"} for call in message.tool_calls]


def tools_for(exa: FakeExa) -> ExaSearchTools:
    return ExaSearchTools(exa)


def test_answers_directly_when_no_search_is_needed():
    groq = FakeGroq([reply("Unknown: no official page retrieved.")])
    answer = run_research("What is 2 + 2?", client=groq, tools=tools_for(FakeExa()), model="m")
    assert answer.text == "Unknown: no official page retrieved."
    assert answer.rounds == 1 and answer.searches == () and not answer.hit_round_limit


def test_runs_search_tool_then_answers_and_records_searches():
    exa = FakeExa()
    groq = FakeGroq(
        [
            reply(tool_calls=[tool_call("c1", "web_search", {"query": "Netflix plans Morocco", "objective": "official MAD prices"})]),
            reply("Standard: 99 MAD/month (https://provider.example/plans)"),
        ]
    )
    answer = run_research("Netflix Standard price in Morocco?", client=groq, tools=tools_for(exa), model="m")
    assert answer.text.startswith("Standard: 99 MAD")
    assert answer.searches == (("Netflix plans Morocco", "official MAD prices"),)
    assert answer.rounds == 2
    second = groq.requests[1]["messages"]
    # The assistant turn is rebuilt without extra fields (e.g. reasoning) and the tool result echoes the call id.
    assert second[2] == {
        "role": "assistant",
        "content": "",
        "tool_calls": [{"id": "c1", "type": "function", "function": {"name": "web_search", "arguments": json.dumps({"query": "Netflix plans Morocco", "objective": "official MAD prices"})}}],
    }
    assert second[3]["role"] == "tool" and second[3]["tool_call_id"] == "c1"


def test_system_prompt_tells_the_model_when_to_search_and_that_memory_is_not_evidence():
    groq = FakeGroq([reply("ok")])
    run_research("q", client=groq, tools=tools_for(FakeExa()), model="m")
    system = groq.requests[0]["messages"][0]
    prompt = system_prompt(tools_for(FakeExa()))
    assert system["role"] == "system" and system["content"] == prompt
    assert prompt.endswith(SEARCH_GUIDANCE)
    assert "memory is never evidence" in prompt
    assert "unexplained difference" in prompt
    assert "Prefer a specific primary or official answer page." in prompt  # Exa-only rule


def test_round_limit_forces_a_final_answer_without_tools():
    search = reply(tool_calls=[tool_call("c", "web_search", {"query": "q", "objective": "o"})])
    groq = FakeGroq([search, search, reply("best effort answer")])
    answer = run_research("q", client=groq, tools=tools_for(FakeExa()), model="m", max_tool_rounds=2)
    assert [r["tool_choice"] for r in groq.requests] == ["auto", "auto", "none"]
    assert answer.text == "best effort answer" and answer.hit_round_limit and len(answer.searches) == 2


def test_rejects_empty_question_and_negative_rounds():
    with pytest.raises(ValueError):
        run_research("  ", client=FakeGroq([]), tools=tools_for(FakeExa()), model="m")
    with pytest.raises(ValueError):
        run_research("q", client=FakeGroq([]), tools=tools_for(FakeExa()), model="m", max_tool_rounds=-1)


def test_exa_tool_definitions_ask_for_query_and_required_objective():
    exa_py = pytest.importorskip("exa_py")
    definitions = ExaSearchTools(exa_py.Exa(api_key="test-key-not-real")).definitions
    names = [tool["function"]["name"] for tool in definitions]
    assert names == ["web_search", "get_contents"]
    params = definitions[0]["function"]["parameters"]
    assert {"query", "objective"} <= set(params["properties"])
    assert "objective" in params["required"]
