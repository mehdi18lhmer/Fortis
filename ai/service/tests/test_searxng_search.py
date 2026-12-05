"""SearXNG search provider and provider selection. A fake HTTP opener: no network, no running SearXNG."""

from __future__ import annotations

import io
import json
import urllib.error
import urllib.parse
from types import SimpleNamespace

import pytest

from fortis_ai.agents.research import run_research, system_prompt
from fortis_ai.config import Settings, get_settings
from fortis_ai.tools.searxng import SNIPPET_CHARS, TOOL_DEFINITION, SearxngSearchTools
from fortis_ai.tools.web_search import SEARCH_GUIDANCE, search_tools

PAYLOAD = {
    "query": "netflix maroc prix",
    "results": [
        {"title": "Netflix plans", "url": "https://help.netflix.com/plans", "content": "Standard  99 MAD\n per month", "publishedDate": "2026-09-02"},
        {"title": "No URL here", "content": "dropped"},
        {"title": "Blog", "url": "https://blog.example/netflix", "content": "x" * 900},
    ],
}


class FakeOpener:
    def __init__(self, payload=PAYLOAD, error=None):
        self.payload, self.error, self.requests = payload, error, []

    def __call__(self, request, timeout):
        self.requests.append((request, timeout))
        if self.error:
            raise self.error
        return io.BytesIO(json.dumps(self.payload).encode("utf-8"))


def call(call_id, name, arguments):
    return SimpleNamespace(id=call_id, function=SimpleNamespace(name=name, arguments=arguments if isinstance(arguments, str) else json.dumps(arguments)))


def test_calls_the_json_api_with_the_query():
    opener = FakeOpener()
    SearxngSearchTools("http://localhost:8888/", opener=opener).search("netflix maroc prix")
    request, timeout = opener.requests[0]
    parsed = urllib.parse.urlparse(request.full_url)
    assert f"{parsed.scheme}://{parsed.netloc}{parsed.path}" == "http://localhost:8888/search"
    assert urllib.parse.parse_qs(parsed.query) == {"q": ["netflix maroc prix"], "format": ["json"]}
    assert timeout == 10.0


def test_formats_results_and_drops_rows_without_url():
    text = SearxngSearchTools("http://localhost:8888", opener=FakeOpener()).search("q")
    assert "Title: Netflix plans\nURL: https://help.netflix.com/plans\nPublished: 2026-09-02\nSnippet: Standard 99 MAD per month" in text
    assert "No URL here" not in text
    blog_snippet = text.split("URL: https://blog.example/netflix\nSnippet: ")[1]
    assert len(blog_snippet) == SNIPPET_CHARS


def test_limits_the_number_of_results():
    payload = {"results": [{"title": str(i), "url": f"https://e.example/{i}", "content": ""} for i in range(20)]}
    text = SearxngSearchTools("http://localhost:8888", opener=FakeOpener(payload), max_results=3).search("q")
    assert text.count("URL: ") == 3


@pytest.mark.parametrize(
    ("error", "expected"),
    [
        (urllib.error.HTTPError("u", 403, "Forbidden", {}, None), "enable `json`"),
        (urllib.error.HTTPError("u", 500, "Error", {}, None), "HTTP 500"),
        (urllib.error.URLError("refused"), "did not respond"),
        (TimeoutError(), "did not respond"),
    ],
)
def test_failures_become_model_readable_errors(error, expected):
    text = SearxngSearchTools("http://localhost:8888", opener=FakeOpener(error=error)).search("q")
    assert text.startswith("Error:") and expected in text


def test_empty_results_and_empty_query():
    tools = SearxngSearchTools("http://localhost:8888", opener=FakeOpener({"results": []}))
    assert tools.search("q") == "No search results found."
    assert tools.search("   ").startswith("Error:")


def test_no_results_because_every_engine_refused_is_an_outage():
    blocked = {"results": [], "unresponsive_engines": [["duckduckgo", "CAPTCHA"], ["google", "Suspended: too many requests"]]}
    text = SearxngSearchTools("http://localhost:8888", opener=FakeOpener(blocked)).search("q")
    assert text.startswith("Error:") and "refused" in text
    # Some engines blocked but others answered: the results are used as usual.
    partly = {"results": [{"title": "T", "url": "https://a.example", "content": "c"}], "unresponsive_engines": [["duckduckgo", "CAPTCHA"]]}
    assert "https://a.example" in SearxngSearchTools("http://localhost:8888", opener=FakeOpener(partly)).search("q")


def test_results_without_a_real_site_are_skipped():
    junk = {"results": [{"title": "Ad", "url": "http:///go/v1/AXaKC", "content": "45 MAD"}, {"title": "T", "url": "https://a.example", "content": "c"}]}
    text = SearxngSearchTools("http://localhost:8888", opener=FakeOpener(junk)).search("q")
    assert "/go/v1" not in text and "https://a.example" in text


def test_handle_tool_calls_answers_every_call():
    tools = SearxngSearchTools("http://localhost:8888", opener=FakeOpener())
    message = SimpleNamespace(tool_calls=[call("a", "web_search", {"query": "q"}), call("b", "get_contents", {}), call("c", "web_search", "not json")])
    replies = tools.handle_tool_calls(message)
    assert [r["tool_call_id"] for r in replies] == ["a", "b", "c"]
    assert replies[0]["content"].startswith("Title: Netflix plans")
    assert replies[1]["content"] == 'Error: unknown tool "get_contents"'
    assert replies[2]["content"].startswith("Error:")


def test_tool_definition_is_a_read_only_query_tool():
    assert TOOL_DEFINITION["function"]["name"] == "web_search"
    assert TOOL_DEFINITION["function"]["parameters"]["required"] == ["query"]


def test_rejects_bad_url():
    with pytest.raises(ValueError):
        SearxngSearchTools("localhost:8888")


def test_research_agent_runs_with_searxng():
    replies = [
        SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=None, tool_calls=[call("c1", "web_search", {"query": "site:netflix.com Morocco plans"})]))]),
        SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content="Standard 99 MAD (https://help.netflix.com/plans)", tool_calls=None))]),
    ]
    requests = []

    def create(**request):
        requests.append(request)
        return replies.pop(0)

    groq = SimpleNamespace(chat=SimpleNamespace(completions=SimpleNamespace(create=create)))
    tools = SearxngSearchTools("http://localhost:8888", opener=FakeOpener())
    answer = run_research("Netflix Standard price in Morocco?", client=groq, tools=tools, model="m")
    assert answer.text.startswith("Standard 99 MAD")
    assert answer.searches == (("site:netflix.com Morocco plans", None),)
    assert requests[1]["messages"][3]["content"].startswith("Title: Netflix plans")
    prompt = system_prompt(tools)
    assert "site:" in prompt and prompt.endswith(SEARCH_GUIDANCE)
    assert "Prefer a specific primary or official answer page." not in prompt  # Exa-only rule


def test_provider_selection(monkeypatch):
    for name in ("SEARCH_PROVIDER", "SEARXNG_URL", "EXA_API_KEY"):
        monkeypatch.delenv(name, raising=False)
    settings = get_settings(load_dotenv=False)
    assert settings.search_provider == "searxng" and settings.searxng_url == "http://localhost:8888"
    assert isinstance(search_tools(settings), SearxngSearchTools)
    monkeypatch.setenv("SEARCH_PROVIDER", "bing")
    with pytest.raises(ValueError):
        get_settings(load_dotenv=False)


def test_exa_provider_needs_its_key():
    from fortis_ai.config import MissingCredentialError

    pytest.importorskip("exa_py")
    with pytest.raises(MissingCredentialError, match="EXA_API_KEY"):
        search_tools(Settings(groq_api_key=None, exa_api_key=None, models={}, search_provider="exa"))
