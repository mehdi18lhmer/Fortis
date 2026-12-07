"""Official VAT lookup (POST /v1/research/tax-lookup): fake Groq, fake search, fake page reader. No network.
All pages, quotes and URLs below are SYNTHETIC test data written for these tests, not copies of real pages."""

from __future__ import annotations

import json
from decimal import Decimal
from types import SimpleNamespace

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents import tax_lookup  # noqa: E402
from fortis_ai.agents.price_lookup import ResearchUnavailable  # noqa: E402
from fortis_ai.agents.tax_lookup import lookup_rates, percent_in_text, rate_with_vat_words  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402

from test_price_lookup import FakeGroq, call, reply  # noqa: E402

OFFICIAL = "https://www.tax.gov.ma/wps/portal/DGI/tva-taux"
BLOG = "https://blog.example/tva-maroc"
SEARCH_RESULTS = (
    f"Title: Taux de la TVA\nURL: {OFFICIAL}\nSnippet: Le taux normal de la TVA est fixé à 20 %.\n\n---\n\n"
    f"Title: TVA au Maroc\nURL: {BLOG}\nSnippet: La TVA sur Netflix au Maroc est de 30 %."
)
OFFICIAL_PAGE = "Accueil\nTVA\nTaux\nLe taux normal de la TVA est fixé à 20 %.\nTaux réduits : 7 %, 10 % et 14 %."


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


def rate(**over):
    base = {"rate_percent": "20", "rate_kind": "STANDARD", "applies_to": "taux normal", "source_url": OFFICIAL,
            "quote": "Le taux normal de la TVA est fixé à 20 %."}
    base.update(over)
    return base


def run(rates, *, page=OFFICIAL_PAGE, search=None, country="MA"):
    groq = FakeGroq([reply(tool_calls=[call("c1", "taux TVA site:tax.gov.ma")]), reply("done"),
                     reply(json.dumps({"rates": rates}))])
    fetched = []

    def fetch(url, allowed):
        fetched.append((url, allowed("www.tax.gov.ma"), allowed("blog.example")))
        return page

    result = lookup_rates(country, client=groq, tools=search or FakeSearch(), model="test-model", fetch=fetch)
    return result, groq, fetched


def test_a_rate_found_again_on_the_tax_authority_page_is_verified():
    result, groq, fetched = run([rate()])
    assert result.status == "COMPLETED"
    [f] = result.findings
    assert (f.rate_percent, f.rate_kind, f.source_domain) == ("20", "STANDARD", "www.tax.gov.ma")
    assert f.official and f.verified
    assert fetched == [(OFFICIAL, True, False)]  # only the tax authority's own pages are read
    # Only the country went into the question, and it names the official sites.
    question = groq.requests[0]["messages"][1]["content"]
    assert "Morocco" in question and "site:tax.gov.ma" in question


def test_a_rate_seen_only_on_another_site_is_kept_unverified_and_never_official():
    result, _, _ = run([rate(source_url=BLOG, rate_percent="30", rate_kind="DIGITAL_SERVICES",
                             quote="La TVA sur Netflix au Maroc est de 30 %.")])
    [f] = result.findings
    assert not f.official and not f.verified


def test_a_rate_the_page_does_not_show_is_not_verified():
    result, _, _ = run([rate()], page="Accueil\nTVA\nTaux réduits : 7 %, 10 % et 14 %.")
    [f] = result.findings
    assert f.official and not f.verified


def test_rates_from_memory_or_not_in_the_quote_are_dropped():
    result, _, _ = run([
        rate(source_url="https://www.tax.gov.ma/other-page"),             # URL the search never returned
        rate(quote="Le taux normal est fixé à 20 %."),                     # no VAT wording in the quote... and not in results
        rate(rate_percent="19", quote="Le taux normal de la TVA est fixé à 20 %."),  # wrong number
        rate(rate_percent="abc"),
        rate(rate_percent="75"),                                            # not a VAT rate
    ])
    assert result.status == "NO_FINDINGS" and result.findings == ()
    assert set(result.dropped) == {"URL_NOT_FROM_SEARCH", "QUOTE_NOT_IN_RESULTS", "NOT_IN_QUOTE", "BAD_RATE"}


def test_the_kind_is_kept_only_when_the_quote_says_it():
    # The quote shows 20 % TVA but not that it is for digital services: never guessed.
    result, _, _ = run([rate(rate_kind="DIGITAL_SERVICES")])
    assert result.findings[0].rate_kind == "OTHER"
    page = OFFICIAL_PAGE + "\nLes services électroniques fournis à distance sont soumis à la TVA au taux de 20 %."
    results = SEARCH_RESULTS + f"\n\n---\n\nTitle: Services numériques\nURL: {OFFICIAL}\nSnippet: Les services électroniques fournis à distance sont soumis à la TVA au taux de 20 %."
    result, _, _ = run([rate(rate_kind="DIGITAL_SERVICES",
                             quote="Les services électroniques fournis à distance sont soumis à la TVA au taux de 20 %.")],
                       page=page, search=FakeSearch(results))
    assert result.findings[0].rate_kind == "DIGITAL_SERVICES" and result.findings[0].verified


def test_a_country_without_a_listed_tax_authority_is_not_researched():
    groq = FakeGroq([])
    result = lookup_rates("US", client=groq, tools=FakeSearch(), model="m", fetch=lambda u, a: None)
    assert result.status == "COUNTRY_NOT_SUPPORTED" and groq.requests == []


@pytest.mark.parametrize("text, expected", [
    ("Le taux normal de la TVA est fixé à 20 %.", True),
    ("TVA 20%", True),
    ("TVA au taux de 20,00 %", True),
    ("VAT: twenty per cent", False),
    ("TVA 120 %", False),
    ("TVA 2 %", False),
    ("الضريبة على القيمة المضافة ٪20", True),
    ("20 pour cent", True),
])
def test_percent_in_text(text, expected):
    assert percent_in_text(Decimal("20"), text) is expected


def test_a_decimal_rate_is_found_with_a_dot_or_a_comma():
    assert percent_in_text(Decimal("5.5"), "taux réduit de 5,5 %")
    assert percent_in_text(Decimal("5.5"), "reduced rate 5.5%")
    assert not percent_in_text(Decimal("5.5"), "15.5%")


def test_the_page_must_show_the_rate_next_to_vat_wording():
    assert rate_with_vat_words(Decimal("20"), "TVA\nTaux\nLe taux normal est fixé à 20 %.")
    # Short wrapped lines (live, impots.gouv.fr): the wording four lines up is still close.
    assert rate_with_vat_words(Decimal("20"), "TVA - Liquidation - Taux - Le taux normal\n1\nLe taux normal est applicable"
                               "\nprévu.\nIl est fixé à 20 % pour la France métropolitaine")
    menu = "Accueil Particuliers Professionnels Partenaires Collectivités International Recherche avancée " * 3
    assert not rate_with_vat_words(Decimal("20"), f"TVA\n{menu}\nRemise de 20 % sur les billets")
    assert not rate_with_vat_words(Decimal("20"), "Remise de 20 % sur les billets.")


def test_groq_down_means_retry_later():
    groq = FakeGroq([RuntimeError("503 from Groq")])
    with pytest.raises(ResearchUnavailable) as error:
        lookup_rates("MA", client=groq, tools=FakeSearch(), model="m", fetch=lambda u, a: None)
    assert error.value.code == "LLM_CALL_FAILED"


TOKEN = "test-token"
BODY = {"schema_version": "ai-api-v1", "request_id": "tax-1", "country": "MA"}


def api(monkeypatch, taxes):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(taxes=taxes))


def test_api_returns_checked_rates(monkeypatch):
    seen = []

    def taxes(country):
        seen.append(country)
        return tax_lookup.TaxLookupResult("COMPLETED", (tax_lookup.TaxFinding(
            "20", "STANDARD", "taux normal", OFFICIAL, "www.tax.gov.ma", True, True, "Le taux normal de la TVA est fixé à 20 %."),),
            "test-model", 900, 1, ())

    response = api(monkeypatch, taxes).post("/v1/research/tax-lookup", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 200 and seen == ["MA"]
    body = response.json()
    assert body["status"] == "COMPLETED" and body["domains_version"] == tax_lookup.TAX_DOMAINS_VERSION
    assert body["findings"][0]["rate_percent"] == "20" and body["findings"][0]["verified"] is True
    assert body["agent"]["prompt_version"] == tax_lookup.PROMPT_VERSION


def test_api_needs_the_token_and_a_country_code(monkeypatch):
    client = api(monkeypatch, lambda c: None)
    assert client.post("/v1/research/tax-lookup", json=BODY).status_code == 401
    assert client.post("/v1/research/tax-lookup", json={**BODY, "country": "Morocco"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422
    assert client.post("/v1/research/tax-lookup", json={**BODY, "provider": "x"}, headers={TOKEN_HEADER: TOKEN}).status_code == 422


def test_api_says_retry_later_when_research_is_down(monkeypatch):
    def down(country):
        raise ResearchUnavailable("LLM_RATE_LIMITED")

    response = api(monkeypatch, down).post("/v1/research/tax-lookup", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 503 and response.json()["detail"] == "LLM_RATE_LIMITED"


def test_every_listed_country_has_plain_host_names_and_the_us_is_not_listed():
    for country, domains in tax_lookup.OFFICIAL_TAX_DOMAINS.items():
        assert country.isupper() and len(country) == 2
        assert all("/" not in d and "." in d for d in domains)
    assert "US" not in tax_lookup.OFFICIAL_TAX_DOMAINS


def test_the_vat_wording_and_kind_may_be_just_before_the_quote():
    # Live 2026-12-07 (France): the rate's sentence starts with "Il", the words "taux normal de la TVA" come before it.
    results = (f"Title: TVA - Taux normal\nURL: {OFFICIAL}\nSnippet: Taux normal de la TVA. "
               f"Il est fixé à 20 % pour la France métropolitaine et la Corse.")
    page = "TVA\nTaux normal\nIl est fixé à 20 % pour la France métropolitaine et la Corse."
    result, _, _ = run([rate(quote="Il est fixé à 20 % pour la France métropolitaine et la Corse.")],
                       page=page, search=FakeSearch(results))
    [f] = result.findings
    assert (f.rate_percent, f.rate_kind, f.verified) == ("20", "STANDARD", True)


def test_vat_wording_far_before_the_quote_does_not_count():
    filler = "Le site présente les démarches en ligne pour les particuliers et les professionnels. " * 4
    results = f"Title: Remises\nURL: {OFFICIAL}\nSnippet: TVA. {filler}Remise de 20 % sur les abonnements."
    result, _, _ = run([rate(quote="Remise de 20 % sur les abonnements.")], search=FakeSearch(results))
    assert result.findings == () and result.dropped == ("NOT_IN_QUOTE",)
