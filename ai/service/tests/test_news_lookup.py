"""Provider news (POST /v1/research/news): fake Groq, fake search. No network. Every article, title, quote, date and
URL below is SYNTHETIC test data written for these tests."""

from __future__ import annotations

import json
from datetime import date

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents import news_lookup  # noqa: E402
from fortis_ai.agents.news_lookup import lookup_news, names_provider, published_on  # noqa: E402
from fortis_ai.agents.price_lookup import ResearchUnavailable  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402

from test_price_lookup import FakeGroq, call, reply  # noqa: E402

TODAY = date(2026, 12, 7)
NEWSROOM = "https://about.netflix.com/en/news/synthetic-plan-update"
REUTERS = "https://www.reuters.com/business/media-telecom/synthetic-netflix-prices-2026-11-20/"
BLOG = "https://random-blog.example/netflix-rumours"


def result(title: str, url: str, published: str, text: str) -> str:
    return f"Title: {title}\nURL: {url}\nPublished: {published}\nAuthor: N/A\nText: {text}"


SEARCH = "\n\n---\n\n".join([
    result("Netflix updates its Standard plan", NEWSROOM, "2026-11-28T00:00:00.000Z",
           "Netflix said the Standard plan now includes downloads on four devices."),
    result("Netflix raises prices in several markets", REUTERS, "2026-11-20T10:00:00.000Z",
           "Netflix raised subscription prices in several countries on Thursday."),
    result("Netflix rumours", BLOG, "2026-12-01", "Netflix will shut down next year, a blogger says."),
    result("Netflix 2025 recap", "https://www.theverge.com/2025/netflix-recap", "2025-06-01T00:00:00.000Z",
           "Netflix added games to every plan."),
    result("Netflix without a date", "https://techcrunch.com/netflix-undated", "N/A", "Netflix tests a new plan."),
])


class FakeSearch:
    definitions = [{"type": "function", "function": {"name": "web_search"}}]
    prompt_rules = ()

    def __init__(self, content=SEARCH):
        self.content = content

    def handle_tool_calls(self, message):
        return [{"role": "tool", "tool_call_id": c.id, "content": self.content} for c in message.tool_calls]


def item(url, quote, topic="PRICE"):
    return {"url": url, "topic": topic, "quote": quote}


def run(items, provider="Netflix", search=None):
    groq = FakeGroq([reply(tool_calls=[call("c1", "Netflix news")]), reply("done"), reply(json.dumps({"items": items}))])
    return lookup_news(provider, "MA", client=groq, tools=search or FakeSearch(), model="test-model", today=TODAY), groq


def test_dated_articles_from_the_newsroom_and_allowed_news_sites_are_kept_newest_first():
    news, groq = run([
        item(REUTERS, "Netflix raised subscription prices in several countries on Thursday."),
        item(NEWSROOM, "Netflix said the Standard plan now includes downloads on four devices.", "FEATURES"),
    ])
    assert news.status == "COMPLETED"
    assert [(n.source_domain, n.official, n.published_on, n.topic) for n in news.items] == [
        ("about.netflix.com", True, "2026-11-28", "FEATURES"),
        ("www.reuters.com", False, "2026-11-20", "PRICE"),
    ]
    # The title shown is the search result's own title, never the model's wording.
    assert news.items[1].title == "Netflix raises prices in several markets"
    # Only the provider and the country went into the question.
    question = groq.requests[0]["messages"][1]["content"]
    assert "Netflix" in question and "Morocco" in question


def test_unlisted_sites_old_undated_and_invented_items_are_dropped():
    news, _ = run([
        item(BLOG, "Netflix will shut down next year, a blogger says.", "AVAILABILITY"),     # not an allowed site
        item("https://www.theverge.com/2025/netflix-recap", "Netflix added games to every plan."),  # older than 90 days
        item("https://techcrunch.com/netflix-undated", "Netflix tests a new plan."),       # no publication date
        item(REUTERS, "Netflix doubled its prices everywhere."),                            # quote not in the result
        item("https://www.reuters.com/other", "Netflix raised subscription prices."),       # URL never returned
    ])
    assert news.status == "NO_FINDINGS" and news.items == ()
    assert set(news.dropped) == {"SOURCE_NOT_ALLOWED", "NOT_RECENT", "NO_DATE", "QUOTE_NOT_IN_RESULTS",
                                 "URL_NOT_FROM_SEARCH"}


def test_the_date_and_title_come_from_the_search_result_even_when_the_page_was_read_too():
    contents = result("N/A", REUTERS, "N/A", "Netflix raised subscription prices in several countries on Thursday. More text.")
    search = FakeSearch(contents + "\n\n---\n\n" + SEARCH)
    news, _ = run([item(REUTERS, "Netflix raised subscription prices in several countries on Thursday.")], search=search)
    assert [(n.title, n.published_on) for n in news.items] == [("Netflix raises prices in several markets", "2026-11-20")]


def test_two_different_dates_for_one_article_are_not_certain():
    twice = SEARCH + "\n\n---\n\n" + result("Netflix raises prices in several markets", REUTERS, "2026-10-01T00:00:00Z",
                                                "Netflix raised subscription prices in several countries on Thursday.")
    news, _ = run([item(REUTERS, "Netflix raised subscription prices in several countries on Thursday.")],
                  search=FakeSearch(twice))
    assert news.items == () and news.dropped == ("NO_DATE",)


def test_an_article_that_does_not_name_the_provider_is_dropped():
    search = FakeSearch(result("Streaming prices rise", REUTERS, "2026-11-20T10:00:00Z",
                               "Several streaming services raised prices this month."))
    news, _ = run([item(REUTERS, "Several streaming services raised prices this month.")], search=search)
    assert news.items == () and news.dropped == ("NOT_ABOUT_PROVIDER",)


def test_duplicates_are_shown_once_and_at_most_five_items():
    blocks = [result(f"Netflix update {i}", f"https://www.reuters.com/netflix-{i}", f"2026-11-{10 + i:02d}T00:00:00Z",
                     f"Netflix announced change number {i}.") for i in range(8)]
    items = [item(f"https://www.reuters.com/netflix-{i}", f"Netflix announced change number {i}.") for i in range(8)]
    news, _ = run(items + items[:2], search=FakeSearch("\n\n---\n\n".join(blocks)))
    assert len(news.items) == news_lookup.MAX_ITEMS
    assert news.items[0].published_on == "2026-11-17"


@pytest.mark.parametrize("provider, text, expected", [
    ("Netflix", "Netflix raises prices", True),
    ("Apple Music", "Apple raises Music prices", True),
    ("Apple Music", "Apple raises iPhone prices", False),
    ("Disney+", "Disney Plus adds a plan", True),
    ("Spotify", "Spotifyish rumours", True),
    ("Spotify", "unspotify news", False),
])
def test_the_provider_must_be_named(provider, text, expected):
    assert names_provider(provider, text) is expected


@pytest.mark.parametrize("block, expected", [
    ("Title: x URL: https://a.example Published: 2026-11-30T00:00:00.000Z Text: y", date(2026, 11, 30)),
    ("Title: x URL: https://a.example Published: 2026-11-30 Snippet: y", date(2026, 11, 30)),
    ("Title: x URL: https://a.example Published: 2026-11-30T08:15:00+01:00 Snippet: y", date(2026, 11, 30)),
    ("Title: x URL: https://a.example Published: N/A Text: y", None),
    ("Title: x URL: https://a.example Snippet: published 2026-11-30", None),
])
def test_the_date_comes_only_from_the_results_published_line(block, expected):
    assert published_on(block) == expected


def test_groq_down_means_retry_later():
    groq = FakeGroq([RuntimeError("503 from Groq")])
    with pytest.raises(ResearchUnavailable) as error:
        lookup_news("Netflix", "MA", client=groq, tools=FakeSearch(), model="m", today=TODAY)
    assert error.value.code == "LLM_CALL_FAILED"


def test_the_allowlist_has_plain_host_names():
    assert all("/" not in d and "." in d and d == d.lower() for d in news_lookup.NEWS_DOMAINS)
    assert len(set(news_lookup.NEWS_DOMAINS)) == len(news_lookup.NEWS_DOMAINS)


TOKEN = "test-token"
BODY = {"schema_version": "ai-api-v1", "request_id": "news-1", "provider": "Netflix", "country": "MA"}


def api(monkeypatch, news):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(news=news))


def test_api_returns_checked_items(monkeypatch):
    seen = []

    def news(provider, country):
        seen.append((provider, country))
        return news_lookup.NewsResult("COMPLETED", (news_lookup.NewsItem(
            "Netflix raises prices in several markets", REUTERS, "www.reuters.com", False, "2026-11-20", "PRICE",
            "Netflix raised subscription prices in several countries on Thursday."),), "test-model", 700, 2, ())

    response = api(monkeypatch, news).post("/v1/research/news", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 200 and seen == [("Netflix", "MA")]
    body = response.json()
    assert body["sources_version"] == news_lookup.SOURCES_VERSION
    assert body["items"][0]["published_on"] == "2026-11-20" and body["items"][0]["official"] is False
    assert body["agent"]["prompt_version"] == news_lookup.PROMPT_VERSION


def test_api_needs_the_token_and_a_valid_request(monkeypatch):
    client = api(monkeypatch, lambda p, c: None)
    assert client.post("/v1/research/news", json=BODY).status_code == 401
    assert client.post("/v1/research/news", json={**BODY, "country": "Morocco"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422
    assert client.post("/v1/research/news", json={**BODY, "user_id": "x"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422


def test_api_says_retry_later_when_research_is_down(monkeypatch):
    def down(provider, country):
        raise ResearchUnavailable("SEARCH_UNAVAILABLE")

    response = api(monkeypatch, down).post("/v1/research/news", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 503 and response.json()["detail"] == "SEARCH_UNAVAILABLE"


class Groq429(Exception):
    """Shaped like groq.RateLimitError: status_code 429, a response with Groq's retry-after header, Groq's message."""

    def __init__(self, message: str, retry_after: str):
        super().__init__(message)
        self.status_code = 429
        self.response = type("R", (), {"headers": {"retry-after": retry_after}})()


DAILY = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per day (TPD): Limit 200000, Used 199997"


def test_groqs_daily_limit_says_when_to_try_again():
    groq = FakeGroq([Groq429(DAILY, "836")])
    with pytest.raises(ResearchUnavailable) as error:
        lookup_news("Netflix", "MA", client=groq, tools=FakeSearch(), model="m", today=TODAY)
    assert error.value.code == "LLM_DAILY_LIMIT" and error.value.retry_after_seconds == 836


def test_a_per_minute_limit_is_still_a_short_retry():
    from fortis_ai.agents.price_lookup import daily_limit_wait
    assert daily_limit_wait(Groq429("on tokens per minute (TPM): Limit 8000", "7")) is None
    assert daily_limit_wait(Groq429("on tokens per minute (TPM)", "900")) == 900  # a wait no lookup can sit out
    assert daily_limit_wait(Groq429(DAILY, "5")) == 60  # daily: never retried within a minute
    assert daily_limit_wait(RuntimeError("boom")) is None
    no_header = Groq429("on tokens per minute (TPM)", "x")
    assert daily_limit_wait(no_header) is None  # a bare 429 stays a short retry
    assert daily_limit_wait(Groq429(DAILY, "x")) == 1800  # daily without a header: half an hour


def test_api_answers_429_with_retry_after_for_the_daily_limit(monkeypatch):
    def tired(provider, country):
        raise ResearchUnavailable("LLM_DAILY_LIMIT", 835.2)

    response = api(monkeypatch, tired).post("/v1/research/news", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 429 and response.headers["retry-after"] == "836"
    assert response.json()["detail"] == "LLM_DAILY_LIMIT"
