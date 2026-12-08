"""The price lookup's time budget (agents/deadline.py). Fake clock, fake Groq, fake search, fake pages:
no network, no sleeping. All providers, prices, pages and URLs are SYNTHETIC test data."""

from __future__ import annotations

import json
from types import SimpleNamespace

import pytest

from fortis_ai import config
from fortis_ai.agents import deadline as deadline_module
from fortis_ai.agents import price_lookup, research
from fortis_ai.agents.deadline import DEADLINE_EXCEEDED, Deadline, DeadlineExceeded
from fortis_ai.agents.price_lookup import ResearchUnavailable, lookup_prices
from fortis_ai.config import Settings

OFFICIAL = "https://help.netflix.com/en/node/24926"
SEARCH_RESULTS = f"Title: Plans and Pricing\nURL: {OFFICIAL}\nSnippet: Standard: 80 MAD/month."
OFFICIAL_PAGE = "Plans and Pricing\nStandard\n80 MAD/month"
FINDING = {"plan": "Standard", "amount": "80", "currency": "MAD", "billing_cycle": "MONTHLY",
           "tax_treatment": "UNKNOWN", "source_url": OFFICIAL, "quote": "Standard: 80 MAD/month"}


class Clock:
    """Monotonic seconds that move only when a fake step says so."""

    def __init__(self) -> None:
        self.now = 1000.0

    def __call__(self) -> float:
        return self.now


def call(call_id: str, query: str) -> SimpleNamespace:
    return SimpleNamespace(id=call_id, type="function",
                           function=SimpleNamespace(name="web_search", arguments=json.dumps({"query": query})))


def reply(content=None, tool_calls=None) -> SimpleNamespace:
    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content, tool_calls=tool_calls))])


class FakeGroq:
    """Each call takes ``seconds`` on the clock (one number for every call, or one per call), then answers
    (or raises) the next scripted item."""

    def __init__(self, clock: Clock, replies, seconds: float | list[float] = 0.0):
        self.clock, self.replies = clock, list(replies)
        self.seconds = list(seconds) if isinstance(seconds, list) else None
        self.each = 0.0 if isinstance(seconds, list) else seconds
        self.requests: list[dict] = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **request):
        self.requests.append(request)
        self.clock.now += self.seconds.pop(0) if self.seconds else self.each
        item = self.replies.pop(0)
        if isinstance(item, Exception):
            raise item
        return item


class FakeSearch:
    definitions = [{"type": "function", "function": {"name": "web_search"}}]
    prompt_rules = ()

    def __init__(self, clock: Clock, seconds: float = 0.0, timeout_seconds: float = 10.0, content=SEARCH_RESULTS):
        self.clock, self.seconds, self.timeout_seconds, self.content = clock, seconds, timeout_seconds, content
        self.queries: list[str] = []

    def handle_tool_calls(self, message):
        out = []
        for c in message.tool_calls:
            self.clock.now += self.seconds
            self.queries.append(json.loads(c.function.arguments)["query"])
            out.append({"role": "tool", "tool_call_id": c.id, "content": self.content})
        return out


def script(*, searches=1):
    """Search round (``searches`` calls) -> final answer -> extraction."""
    calls = [call(f"c{i}", "netflix prices site:netflix.com") for i in range(searches)]
    return [reply(tool_calls=calls), reply("done"), reply(json.dumps({"findings": [FINDING]}))]


def run(clock, budget, *, groq_seconds=0.0, search=None, fetch_seconds=0.0, groq=None, page=OFFICIAL_PAGE):
    groq = groq or FakeGroq(clock, script(), seconds=groq_seconds)
    search = search or FakeSearch(clock)
    fetched: list[str] = []

    def fetch(url, allowed):
        fetched.append(url)
        clock.now += fetch_seconds
        return page

    def sleep(seconds):  # a wait after a Groq 429 moves the fake clock, never the real one
        clock.now += seconds

    result = lookup_prices("Netflix", "Standard", "MA", client=groq, tools=search, model="test-model", fetch=fetch,
                           deadline=Deadline(budget, clock=clock), sleep=sleep)
    return result, groq, search, fetched


def lookup_error(*args, **kwargs) -> ResearchUnavailable:
    with pytest.raises(ResearchUnavailable) as raised:
        run(*args, **kwargs)
    return raised.value


# ---- the Deadline itself ---------------------------------------------------------------------------

def test_deadline_counts_down_on_the_injected_clock():
    clock = Clock()
    d = Deadline(30, clock=clock)
    assert d.remaining() == 30 and not d.expired()
    clock.now += 25
    assert d.remaining() == 5
    assert d.timeout(40) == 5 and d.timeout(3) == 3  # never past the deadline, never above the cap
    clock.now += 10
    assert d.remaining() == 0 and d.expired()


def test_require_refuses_a_step_that_needs_more_than_is_left():
    clock = Clock()
    d = Deadline(12, clock=clock)
    d.require("STEP", 10)  # 12 s left > 10 s needed
    clock.now += 2
    with pytest.raises(DeadlineExceeded) as raised:
        d.require("PAGE_FETCH", 10)  # exactly 10 s left is not enough
    assert raised.value.step == "PAGE_FETCH"


@pytest.mark.parametrize("seconds", [0, -1, float("nan")])
def test_a_deadline_needs_a_positive_budget(seconds):
    with pytest.raises(ValueError):
        Deadline(seconds)


# ---- the lookup within its budget ------------------------------------------------------------------

def test_a_lookup_within_its_budget_completes_and_every_groq_call_has_a_capped_timeout():
    clock = Clock()
    result, groq, search, fetched = run(clock, 120, groq_seconds=20, search=FakeSearch(clock, seconds=5), fetch_seconds=3)

    assert result.status == "COMPLETED" and result.findings[0].verified
    assert fetched == [OFFICIAL] and search.queries
    # Calls start at 120 s, 95 s and 72 s left: each timeout is the 40 s cap, never more than the time left.
    assert [r["timeout"] for r in groq.requests] == [40.0, 40.0, 40.0]


def test_late_groq_calls_get_only_the_time_that_is_left():
    clock = Clock()
    _, groq, _, _ = run(clock, 61, groq_seconds=25)
    # 61 s left, then 36 s, then 11 s (enough for the 10 s page fetch): the third call may wait 11 s, not 40 s.
    assert [r["timeout"] for r in groq.requests] == [40.0, 36.0, 11.0]


def test_without_a_deadline_nothing_changes():
    clock = Clock()
    groq = FakeGroq(clock, script())
    lookup_prices("Netflix", "Standard", "MA", client=groq, tools=FakeSearch(clock), model="m",
                  fetch=lambda url, allowed: OFFICIAL_PAGE)
    assert all("timeout" not in r for r in groq.requests)


# ---- each step is refused once there is no time for it ---------------------------------------------

def test_no_groq_call_starts_with_less_than_the_minimum_left():
    clock = Clock()
    error = lookup_error(clock, 60, groq_seconds=28)  # 60 -> 32 -> 4 s left before the extraction call
    assert error.code == DEADLINE_EXCEEDED


def test_the_extraction_call_is_never_made_after_the_budget_is_spent():
    clock = Clock()
    groq = FakeGroq(clock, script(), seconds=28)
    with pytest.raises(ResearchUnavailable) as raised:
        run(clock, 60, groq=groq)
    assert raised.value.code == DEADLINE_EXCEEDED
    assert len(groq.requests) == 2  # search round + answer; the extraction was refused before it was sent


def test_a_search_round_is_not_started_without_time_for_each_search():
    clock = Clock()
    groq = FakeGroq(clock, script(searches=3), seconds=0)
    search = FakeSearch(clock, timeout_seconds=10)
    # 3 searches x 10 s = 30 s needed, 25 s left
    assert lookup_error(clock, 25, groq=groq, search=search).code == DEADLINE_EXCEEDED
    assert search.queries == []  # nothing was sent to the search engine


def test_a_search_tool_without_its_own_timeout_is_counted_at_the_default():
    clock = Clock()
    groq = FakeGroq(clock, script(searches=2), seconds=0)
    search = FakeSearch(clock)
    search.timeout_seconds = None  # e.g. Exa: no timeout Fortis knows of
    with pytest.raises(ResearchUnavailable):
        run(clock, research.SEARCH_CALL_SECONDS * 2, groq=groq, search=search)
    assert search.queries == []


def test_an_official_page_is_not_fetched_without_time_for_the_fetch():
    clock = Clock()
    search = FakeSearch(clock, seconds=52)  # after the search: 60 - 52 = 8 s left, a fetch needs 10 s
    groq = FakeGroq(clock, script(), seconds=0)
    with pytest.raises(ResearchUnavailable) as raised:
        run(clock, 60, groq=groq, search=search)
    assert raised.value.code == DEADLINE_EXCEEDED


def test_a_page_read_while_checking_findings_also_respects_the_budget(monkeypatch):
    clock = Clock()
    # No page is read before the extraction, so the official finding's page is read while checking it. The
    # extraction call answers with 5 s left: too little for a 10 s page fetch.
    monkeypatch.setattr(price_lookup, "official_urls", lambda evidence, domains: [])
    groq = FakeGroq(clock, script(), seconds=[0, 0, 55])
    error = lookup_error(clock, 60, groq=groq)
    assert error.code == DEADLINE_EXCEEDED
    assert len(groq.requests) == 3  # the extraction ran; only the page read was refused


def test_a_call_cut_short_by_its_capped_timeout_is_reported_as_the_deadline():
    clock = Clock()

    class Timeout(Exception):
        pass

    def timed_out(**request):
        clock.now += request["timeout"]  # the SDK waited the whole (capped) timeout
        raise Timeout("Request timed out.")

    groq = FakeGroq(clock, [])
    groq.chat.completions.create = timed_out
    with pytest.raises(ResearchUnavailable) as raised:
        run(clock, 30, groq=groq)
    assert raised.value.code == DEADLINE_EXCEEDED


def test_a_provider_failure_with_time_left_keeps_its_own_code():
    clock = Clock()
    rate_limited = Exception("rate limited")
    rate_limited.status_code = 429  # type: ignore[attr-defined]
    with pytest.raises(ResearchUnavailable) as raised:
        run(clock, 120, groq=FakeGroq(clock, [rate_limited] * 4))  # still limited after every wait
    assert raised.value.code == "LLM_RATE_LIMITED"
    with pytest.raises(ResearchUnavailable) as raised:
        run(clock, 120, groq=FakeGroq(clock, [RuntimeError("boom")]))
    assert raised.value.code == "LLM_CALL_FAILED"


# ---- production wiring and configuration -----------------------------------------------------------

def test_the_production_lookup_turns_sdk_retries_off_and_uses_the_configured_budget(monkeypatch):
    built: dict = {}
    clock = Clock()
    groq = FakeGroq(clock, script())

    class Client:
        def with_options(self, **options):
            built["options"] = options
            return groq

    def fake_groq_client(settings, *, timeout_seconds):
        built["timeout_seconds"] = timeout_seconds
        return Client()

    budgets: list[float] = []
    real_deadline = price_lookup.Deadline

    def recording_deadline(seconds, **kwargs):
        budgets.append(seconds)
        return real_deadline(seconds, clock=clock)

    import fortis_ai.llm.groq as groq_module
    import fortis_ai.tools.page_fetch as page_fetch
    import fortis_ai.tools.web_search as web_search
    monkeypatch.setattr(groq_module, "groq_client", fake_groq_client)
    monkeypatch.setattr(web_search, "search_tools", lambda settings: FakeSearch(clock))
    monkeypatch.setattr(page_fetch, "fetch_text", lambda url, allowed: OFFICIAL_PAGE)
    monkeypatch.setattr(price_lookup, "Deadline", recording_deadline)

    settings = Settings(groq_api_key="test", exa_api_key=None, models={"research": "m"},
                        research_lookup_deadline_seconds=90.0)
    result = price_lookup.lookup("Netflix", "Standard", "MA", settings=settings)

    assert result.status == "COMPLETED"
    assert built == {"timeout_seconds": research.LLM_CALL_SECONDS, "options": {"max_retries": 0}}
    assert budgets == [90.0]
    assert all(r["timeout"] <= 40.0 for r in groq.requests)


def test_the_budget_defaults_below_the_backend_timeout(monkeypatch):
    monkeypatch.delenv("RESEARCH_LOOKUP_DEADLINE_SECONDS", raising=False)
    settings = config.get_settings(load_dotenv=False)
    assert settings.research_lookup_deadline_seconds == 120.0 < 150.0


def test_the_budget_can_be_configured(monkeypatch):
    monkeypatch.setenv("RESEARCH_LOOKUP_DEADLINE_SECONDS", "95.5")
    assert config.get_settings(load_dotenv=False).research_lookup_deadline_seconds == 95.5


@pytest.mark.parametrize("raw", ["0", "5", "141", "150", "abc", "nan", "inf", "-10"])
def test_a_budget_outside_the_safe_range_is_refused(monkeypatch, raw):
    monkeypatch.setenv("RESEARCH_LOOKUP_DEADLINE_SECONDS", raw)
    with pytest.raises(ValueError, match="RESEARCH_LOOKUP_DEADLINE_SECONDS"):
        config.get_settings(load_dotenv=False)


def test_the_api_answers_503_with_the_deadline_code_and_no_input(monkeypatch):
    pytest.importorskip("fastapi")
    from fastapi.testclient import TestClient

    from fortis_ai.api.app import TOKEN_HEADER, create_app

    def out_of_time(provider, plan, country):
        raise ResearchUnavailable(DEADLINE_EXCEEDED)

    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", "test-token")
    client = TestClient(create_app(prices=out_of_time))
    response = client.post("/v1/research/lookup", headers={TOKEN_HEADER: "test-token"},
                           json={"schema_version": "ai-api-v1", "request_id": "lookup-1", "provider": "Netflix",
                                 "plan": None, "country": "MA"})
    assert response.status_code == 503
    assert response.json() == {"detail": "LOOKUP_DEADLINE_EXCEEDED"}
    assert "Netflix" not in response.text


def test_the_deadline_code_is_a_safe_backend_code():
    # The backend stores error codes matching [A-Z0-9_]{1,60} (V12/V13 constraints).
    import re
    assert re.fullmatch(r"[A-Z0-9_]{1,60}", deadline_module.DEADLINE_EXCEEDED)


def test_a_short_rate_limit_in_the_search_step_is_waited_out_once():
    # Live 2026-12-07: Groq answered 429 "try again in 1.34 s" to the search step of a VAT lookup.
    clock = Clock()
    rate_limited = Exception("rate limited")
    rate_limited.status_code = 429  # type: ignore[attr-defined]
    rate_limited.response = SimpleNamespace(headers={"retry-after": "2"})  # type: ignore[attr-defined]
    result, groq, _, _ = run(clock, 120, groq=FakeGroq(clock, [rate_limited, *script()]))
    assert result.status == "COMPLETED" and clock.now >= 2


def test_a_long_tool_result_is_shortened_for_the_model_but_kept_whole_as_evidence():
    from fortis_ai.agents import research
    long = "x" * (research.MAX_TOOL_RESULT_CHARS + 500)
    shortened = research._shortened({"role": "tool", "tool_call_id": "c1", "content": long})
    assert len(shortened["content"]) < len(long) and shortened["content"].endswith("[shortened by Fortis]")
    assert shortened["tool_call_id"] == "c1"
    small = {"role": "tool", "tool_call_id": "c2", "content": "short"}
    assert research._shortened(small) is small


def test_search_results_together_stay_within_a_total_budget():
    from fortis_ai.agents import research
    assert research.MAX_TOOL_RESULT_CHARS < research.MAX_TOOL_CHARS_TOTAL
    # Past the total, a result keeps only a short start.
    late = research._shortened({"role": "tool", "content": "y" * 5000}, allowance=0)
    assert len(late["content"]) <= research.MIN_TOOL_RESULT_CHARS + len("\n[shortened by Fortis]")


def test_a_tool_call_on_the_last_round_keeps_the_evidence_already_found():
    # Live 2026-12-07: Groq answered 400 "Tool choice is none, but model called a tool" on the last round.
    from fortis_ai.agents import research
    clock = Clock()
    refused = Exception("Error code: 400 - Tool choice is none, but model called a tool")
    refused.status_code = 400  # type: ignore[attr-defined]
    rounds = [reply(tool_calls=[call(f"c{i}", "netflix prix site:netflix.com")]) for i in range(research.DEFAULT_MAX_TOOL_ROUNDS)]
    answer = research.run_research("question", client=FakeGroq(clock, [*rounds, refused]), tools=FakeSearch(clock),
                                   model="m")
    assert answer.text == "" and answer.hit_round_limit and answer.evidence
