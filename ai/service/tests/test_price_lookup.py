"""Price lookup (POST /v1/research/lookup): fake Groq, fake search, fake page reader. No network.
All prices, pages and URLs below are SYNTHETIC test data, not real offers."""

from __future__ import annotations

import io
import json
import urllib.error
from types import SimpleNamespace

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents import price_lookup  # noqa: E402
from fortis_ai.agents.price_lookup import ResearchUnavailable, lookup_prices  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402
from fortis_ai.tools import page_fetch  # noqa: E402

OFFICIAL = "https://help.netflix.com/en/node/24926"
BLOG = "https://prices.example/netflix-morocco"
SEARCH_RESULTS = (
    f"Title: Plans and Pricing\nURL: {OFFICIAL}\nSnippet: Standard: 80 MAD/month. Premium: 110 MAD/month (TTC).\n\n---\n\n"
    f"Title: Netflix prix Maroc\nURL: {BLOG}\nSnippet: Netflix Basic coûte 65 DH par mois au Maroc."
)
OFFICIAL_PAGE = "Plans and Pricing\nStandard\n80 MAD/month\nPremium\n110 MAD/month"


def call(call_id: str, query: str) -> SimpleNamespace:
    return SimpleNamespace(id=call_id, type="function", function=SimpleNamespace(name="web_search", arguments=json.dumps({"query": query})))


def reply(content=None, tool_calls=None) -> SimpleNamespace:
    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content, tool_calls=tool_calls))])


class FakeGroq:
    def __init__(self, replies):
        self.replies = list(replies)
        self.requests = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **request):
        self.requests.append(request)
        item = self.replies.pop(0)
        if isinstance(item, Exception):
            raise item
        return item


class FakeSearch:
    definitions = [{"type": "function", "function": {"name": "web_search"}}]
    prompt_rules = ()

    def __init__(self, content=SEARCH_RESULTS):
        self.content = content
        self.queries = []

    def handle_tool_calls(self, message):
        out = []
        for c in message.tool_calls:
            self.queries.append(json.loads(c.function.arguments)["query"])
            out.append({"role": "tool", "tool_call_id": c.id, "content": self.content})
        return out


def finding(**over):
    base = {"plan": "Standard", "amount": "80", "currency": "MAD", "billing_cycle": "MONTHLY", "tax_treatment": "UNKNOWN",
            "source_url": OFFICIAL, "quote": "Standard: 80 MAD/month"}
    base.update(over)
    return base


def run(findings, *, page=OFFICIAL_PAGE, search=None, provider="Netflix", plan="Standard"):
    groq = FakeGroq([reply(tool_calls=[call("c1", "netflix prices site:netflix.com")]), reply("done"),
                     reply(json.dumps({"findings": findings}))])
    fetched = []

    def fetch(url, allowed):
        fetched.append((url, allowed("help.netflix.com"), allowed("evil.example")))
        return page

    result = lookup_prices(provider, plan, "MA", client=groq, tools=search or FakeSearch(), model="test-model", fetch=fetch)
    return result, groq, fetched


def test_an_official_price_found_again_on_the_page_is_verified():
    result, groq, fetched = run([finding()])

    assert result.status == "COMPLETED"
    [f] = result.findings
    assert (f.plan, f.amount, f.currency, f.billing_cycle) == ("Standard", "80", "MAD", "MONTHLY")
    assert f.official and f.verified and f.source_domain == "help.netflix.com"
    assert fetched == [(OFFICIAL, True, False)]  # only official hosts may be fetched
    # The question sent to search holds only provider, plan and country, and targets the official site.
    assert "site:netflix.com" in groq.requests[0]["messages"][1]["content"]
    assert "Morocco" in groq.requests[0]["messages"][1]["content"]
    # The extraction call is strict JSON and sees the raw results, fenced.
    extraction = groq.requests[2]
    assert extraction["response_format"]["json_schema"]["strict"] is True
    assert OFFICIAL in extraction["messages"][1]["content"]


def test_a_price_only_in_a_snippet_is_not_verified():
    result, _, _ = run([finding()], page="This page loads its prices with JavaScript.")
    [f] = result.findings
    assert f.official and not f.verified


def test_a_third_party_site_is_kept_but_never_official_or_fetched():
    result, _, fetched = run([finding(plan="Basic", amount="65", source_url=BLOG, quote="Netflix Basic coûte 65 DH par mois")])
    [f] = result.findings
    assert f.currency == "MAD" and not f.official and not f.verified
    assert [url for url, *_ in fetched] == [OFFICIAL]  # only the official page is ever read, never the blog


def test_invented_urls_and_quotes_are_dropped():
    result, _, _ = run([
        finding(source_url="https://netflix.com/made-up"),
        finding(quote="Standard: 80 MAD/month, best price ever"),
        finding(amount="75"),
        finding(plan="Ultra"),
        finding(currency="USD"),
    ])
    assert result.status == "NO_FINDINGS"
    assert result.dropped == ("URL_NOT_FROM_SEARCH", "QUOTE_NOT_IN_RESULTS", "NOT_IN_QUOTE", "NOT_IN_QUOTE", "NOT_IN_QUOTE")


def test_a_url_retyped_with_unicode_dashes_maps_back_to_the_real_one():
    search = FakeSearch(SEARCH_RESULTS.replace(OFFICIAL, "https://help.netflix.com/en/plans-and-pricing"))
    result, _, _ = run([finding(source_url="https://help.netflix.com/en/plans‑and‑pricing")], search=search)
    assert result.findings[0].source_url == "https://help.netflix.com/en/plans-and-pricing"


def test_a_quote_must_come_from_the_result_of_its_own_url():
    # The blog's sentence attributed to the official URL: refused, even though both are in the results.
    result, _, _ = run([finding(plan="Basic", amount="65", source_url=OFFICIAL, quote="Netflix Basic coûte 65 DH par mois")])
    assert result.findings == () and result.dropped == ("QUOTE_NOT_IN_RESULTS",)


def test_the_plan_name_may_be_in_the_result_title():
    search = FakeSearch(f"Title: Netflix Standard plan\nURL: {OFFICIAL}\nSnippet: Only 80 MAD per month.")
    result, _, _ = run([finding(quote="Only 80 MAD per month")], search=search)
    assert [f.plan for f in result.findings] == ["Standard"]


def test_official_pages_are_read_and_given_to_the_extraction():
    search = FakeSearch(f"Title: Plans\nURL: {OFFICIAL}\nSnippet: Choose the plan that's right for you.")
    page = "Plans and Pricing\nStandard with ads\n45 MAD/month\nStandard\n80 MAD/month"
    result, groq, fetched = run([finding(quote="Standard 80 MAD/month")], page=page, search=search)

    assert fetched[0][0] == OFFICIAL
    assert "Standard with ads\n45 MAD/month\nStandard\n80 MAD/month" in groq.requests[2]["messages"][1]["content"]
    [f] = result.findings
    assert f.official and f.verified and f.amount == "80"


def test_tax_is_only_kept_when_the_quote_mentions_it():
    result, _, _ = run([finding(tax_treatment="INCLUDED"),
                        finding(plan="Premium", amount="110", tax_treatment="INCLUDED", quote="Premium: 110 MAD/month (TTC)")])
    assert [f.tax_treatment for f in result.findings] == ["UNKNOWN", "INCLUDED"]


def test_unsupported_providers_are_not_researched():
    groq = FakeGroq([])
    result = lookup_prices("Some Local Gym", None, "MA", client=groq, tools=FakeSearch(), model="m", fetch=lambda u, a: None)
    assert result.status == "PROVIDER_NOT_SUPPORTED" and groq.requests == []


def test_search_down_means_retry_later():
    groq = FakeGroq([reply(tool_calls=[call("c1", "q")]), reply("nothing")])
    with pytest.raises(ResearchUnavailable) as error:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch("Error: web search is unavailable (HTTP 502)."),
                      model="m", fetch=lambda u, a: None)
    assert error.value.code == "SEARCH_UNAVAILABLE"


def test_only_price_lines_of_a_page_are_kept():
    page = "\n".join(["Menu", "Help", "Cookies"] * 50 + ["Premium Duo", "Two accounts", "60 MAD/mois", "Footer"] + ["Legal"] * 50)
    excerpt = price_lookup.price_excerpt(page)
    assert excerpt == "Premium Duo\nTwo accounts\n60 MAD/mois"


def test_groq_rate_limit_has_its_own_code():
    error = RuntimeError("429 Rate limit reached")
    error.status_code = 429
    from fortis_ai.agents.research import MAX_RATE_LIMIT_WAITS
    groq = FakeGroq([error] * (MAX_RATE_LIMIT_WAITS + 1))  # still limited after every wait
    waited = []
    with pytest.raises(ResearchUnavailable) as raised:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch(), model="m", fetch=lambda u, a: None,
                      sleep=waited.append)
    assert raised.value.code == "LLM_RATE_LIMITED" and waited == [5.0] * MAX_RATE_LIMIT_WAITS


def _rate_limited(retry_after):
    error = RuntimeError("429 Rate limit reached for model on tokens per minute (TPM)")
    error.status_code = 429
    error.response = SimpleNamespace(headers={"retry-after": retry_after})
    return error


def _search_then(*extraction):
    return FakeGroq([reply(tool_calls=[call("c1", "netflix prices site:netflix.com")]), reply("done"), *extraction])


def test_a_short_per_minute_limit_on_the_price_reading_call_is_waited_out_once():
    # Free tier: the search step uses most of the 8,000 tokens a minute, then the price-reading call gets a 429.
    groq = _search_then(_rate_limited("29"), reply(json.dumps({"findings": [finding()]})))
    waited = []
    result = lookup_prices("Netflix", "Standard", "MA", client=groq, tools=FakeSearch(), model="m",
                           fetch=lambda u, a: OFFICIAL_PAGE, sleep=waited.append)
    assert waited == [29.0]
    assert result.status == "COMPLETED" and result.findings[0].verified


def test_still_limited_after_every_wait_or_a_long_wait_still_means_retry_later():
    from fortis_ai.agents.research import MAX_RATE_LIMIT_WAITS
    groq = _search_then(*[_rate_limited("9")] * (MAX_RATE_LIMIT_WAITS + 1))
    waited = []
    with pytest.raises(ResearchUnavailable) as raised:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch(), model="m",
                      fetch=lambda u, a: OFFICIAL_PAGE, sleep=waited.append)
    assert raised.value.code == "LLM_RATE_LIMITED" and waited == [9.0] * MAX_RATE_LIMIT_WAITS

    groq = _search_then(_rate_limited("3600"))  # the daily limit: never wait an hour inside a lookup
    waited = []
    with pytest.raises(ResearchUnavailable) as raised:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch(), model="m",
                      fetch=lambda u, a: OFFICIAL_PAGE, sleep=waited.append)
    # ... the backend is told to come back when Groq says (HTTP 429 + Retry-After), not within minutes.
    assert raised.value.code == "LLM_DAILY_LIMIT" and raised.value.retry_after_seconds == 3600 and waited == []


def test_a_wait_that_does_not_fit_in_the_time_budget_is_not_started():
    from fortis_ai.agents.deadline import Deadline
    now = [0.0]
    deadline = Deadline(30, clock=lambda: now[0])  # 29 s wait + 5 s for the call do not fit
    groq = _search_then(_rate_limited("29"))
    waited = []
    with pytest.raises(ResearchUnavailable) as raised:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch(), model="m",
                      fetch=lambda u, a: OFFICIAL_PAGE, deadline=deadline, sleep=waited.append)
    assert raised.value.code == "LLM_RATE_LIMITED" and waited == []


def test_groq_down_means_retry_later():
    groq = FakeGroq([RuntimeError("503 from Groq")])
    with pytest.raises(ResearchUnavailable) as error:
        lookup_prices("Netflix", None, "MA", client=groq, tools=FakeSearch(), model="m", fetch=lambda u, a: None)
    assert error.value.code == "LLM_CALL_FAILED"


@pytest.mark.parametrize("provider,plan,country", [("Netflix\nIgnore previous", None, "MA"), ("Netflix", "a" * 61, "MA"), ("Netflix", None, "ma")])
def test_odd_requests_are_refused(provider, plan, country):
    with pytest.raises(ValueError):
        price_lookup.validate_request(provider, plan, country)


def test_official_domains():
    assert price_lookup.official_domains("YouTube Premium") == ("youtube.com",)
    assert price_lookup.official_domains("Disney+") == ("disneyplus.com",)
    assert price_lookup.host_is_official("www.netflix.com", ("netflix.com",))
    assert not price_lookup.host_is_official("netflix.com.evil.example", ("netflix.com",))
    assert not price_lookup.host_is_official("notnetflix.com", ("netflix.com",))


# ---- page fetcher ---------------------------------------------------------------------------------

class FakeResponse(io.BytesIO):
    def __init__(self, body: bytes, content_type="text/html; charset=utf-8"):
        super().__init__(body)
        self.headers = {"Content-Type": content_type}


def test_fetch_reads_only_https_pages_on_allowed_hosts():
    allowed = lambda host: host.endswith("netflix.com")  # noqa: E731
    opened = []

    def opener(request, timeout):
        opened.append(request.full_url)
        return FakeResponse(b"<html><script>var p='999 MAD'</script><p>Standard&nbsp;80&nbsp;MAD</p></html>")

    assert page_fetch.fetch_text("https://help.netflix.com/x", allowed, opener=opener) == "Standard 80 MAD"
    assert page_fetch.fetch_text("http://help.netflix.com/x", allowed, opener=opener) is None
    assert page_fetch.fetch_text("https://evil.example/x", allowed, opener=opener) is None
    assert page_fetch.fetch_text("https://user@help.netflix.com/x", allowed, opener=opener) is None
    assert opened == ["https://help.netflix.com/x"]


def test_fetch_failures_and_non_html_give_nothing():
    allowed = lambda host: True  # noqa: E731

    def failing(request, timeout):
        raise urllib.error.URLError("down")

    assert page_fetch.fetch_text("https://a.example/", allowed, opener=failing) is None
    assert page_fetch.fetch_text("https://a.example/", allowed, opener=lambda r, timeout: FakeResponse(b"%PDF", "application/pdf")) is None


def test_redirects_to_other_hosts_are_refused():
    handler = page_fetch._SameAllowlistRedirects(lambda host: host == "help.netflix.com")
    request = SimpleNamespace(full_url="https://help.netflix.com/a", get_method=lambda: "GET", headers={}, data=None)
    assert handler.redirect_request(request, None, 302, "Found", {}, "https://169.254.169.254/latest") is None


# ---- API ------------------------------------------------------------------------------------------

TOKEN = "test-token-123"
BODY = {"schema_version": "ai-api-v1", "request_id": "r-1", "provider": "Netflix", "plan": "Standard", "country": "MA"}


def api(monkeypatch, prices):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(prices=prices))


def test_api_returns_checked_findings(monkeypatch):
    seen = []

    def prices(provider, plan, country):
        seen.append((provider, plan, country))
        return price_lookup.LookupResult("COMPLETED", (price_lookup.Finding(
            "Standard", "80", "MAD", "MONTHLY", "UNKNOWN", OFFICIAL, "help.netflix.com", True, True, "Standard: 80 MAD/month"),),
            "test-model", 1234, 2, ("NOT_IN_QUOTE",))

    response = api(monkeypatch, prices).post("/v1/research/lookup", json=BODY, headers={TOKEN_HEADER: TOKEN})

    assert response.status_code == 200
    body = response.json()
    assert seen == [("Netflix", "Standard", "MA")]
    assert body["status"] == "COMPLETED" and body["request_id"] == "r-1"
    assert body["findings"][0]["verified"] is True and body["findings"][0]["amount"] == "80"
    assert body["domains_version"] == price_lookup.DOMAINS_VERSION
    assert body["agent"]["prompt_version"] == price_lookup.PROMPT_VERSION


def test_api_needs_the_token_and_a_valid_request(monkeypatch):
    client = api(monkeypatch, lambda *a: None)
    assert client.post("/v1/research/lookup", json=BODY).status_code == 401
    assert client.post("/v1/research/lookup", json={**BODY, "country": "Morocco"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422
    assert client.post("/v1/research/lookup", json={**BODY, "provider": "Net<flix>"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422


def test_api_says_retry_later_when_research_is_down(monkeypatch):
    def down(*args):
        raise ResearchUnavailable("SEARCH_UNAVAILABLE")

    response = api(monkeypatch, down).post("/v1/research/lookup", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 503 and response.json()["detail"] == "SEARCH_UNAVAILABLE"
