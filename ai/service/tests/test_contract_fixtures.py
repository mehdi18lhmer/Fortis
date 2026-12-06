"""The shared Java <-> Python contract fixtures in docs/contracts/ai-api-v1 (ARCHITECTURE.md §21.5: one versioned
contract source for JSON used by two services).

- Every request fixture is accepted by the real route (and its Pydantic model).
- Every response fixture is EXACTLY what the real route returns for its request, with a fake model and fake
  search (no network). ``latency_ms`` is the only field normalized (to 0).
- No fixture holds personal data, a secret or a real-looking id.
- The error codes listed in errors.json are the ones the code can raise.

To refresh the response files after an intended contract change, run with FORTIS_REGENERATE_CONTRACTS=1 and
review the diff: a changed response is a contract change the backend must see.
"""

from __future__ import annotations

import json
import os
import re
from pathlib import Path
from types import SimpleNamespace

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents import price_lookup  # noqa: E402
from fortis_ai.agents import recommendation as recommendation_agent  # noqa: E402
from fortis_ai.api import recommendation_wire  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, LookupRequest, LookupResponse, create_app  # noqa: E402

CONTRACTS = Path(__file__).resolve().parents[3] / "docs" / "contracts" / "ai-api-v1"
SOURCE = Path(__file__).resolve().parents[1] / "fortis_ai"
TOKEN = "test-token-contracts"
MODEL = "openai/gpt-oss-120b"
REGENERATE = os.environ.get("FORTIS_REGENERATE_CONTRACTS") == "1"

# ---- deterministic fakes (SYNTHETIC search results, page and model answers) -------------------------

OFFICIAL = "https://help.netflix.com/en/node/24926"
SEARCH_RESULTS = f"Title: Plans and Pricing\nURL: {OFFICIAL}\nSnippet: Standard: 80 MAD/month. Premium: 110 MAD/month."
OFFICIAL_PAGE = "Plans and Pricing\nStandard\n80 MAD/month\nPremium\n110 MAD/month"
EXTRACTED = {"findings": [
    {"plan": "Standard", "amount": "80", "currency": "MAD", "billing_cycle": "MONTHLY", "tax_treatment": "UNKNOWN",
     "source_url": OFFICIAL, "quote": "Standard: 80 MAD/month"},
    {"plan": "Premium", "amount": "120", "currency": "MAD", "billing_cycle": "MONTHLY", "tax_treatment": "UNKNOWN",
     "source_url": OFFICIAL, "quote": "Premium: 120 MAD/month"},  # not in the results: dropped (NOT grounded)
]}
RECOMMENDATIONS = {"recommendations": [
    {"item": "s1", "action": "REVIEW",
     "explanation": "You pay 110.00 MAD a month for Canva Pro, 11.00 MAD more than the official price on canva.com "
                    "checked on 2026-12-01. It renews on 2026-12-21, so it may be worth a look before then.",
     "facts_used": ["COST", "PRICE_CHECK", "RENEWAL"]},
    {"item": "s2", "action": "KEEP",
     "explanation": "Netflix costs 99.00 MAD per month. You told us it is great value.",
     "facts_used": ["COST"]},
]}


def _reply(content=None, tool_calls=None) -> SimpleNamespace:
    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content, tool_calls=tool_calls))])


class FakeGroq:
    def __init__(self, replies):
        self.replies = list(replies)
        self.requests: list[dict] = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **request):
        self.requests.append(request)
        return self.replies.pop(0)


class FakeSearch:
    definitions = [{"type": "function", "function": {"name": "web_search"}}]
    prompt_rules = ()
    timeout_seconds = 10.0

    def handle_tool_calls(self, message):
        return [{"role": "tool", "tool_call_id": c.id, "content": SEARCH_RESULTS} for c in message.tool_calls]


def fake_lookup(provider, plan, country):
    search_call = SimpleNamespace(id="c1", type="function", function=SimpleNamespace(
        name="web_search", arguments=json.dumps({"query": "netflix prices site:netflix.com"})))
    groq = FakeGroq([_reply(tool_calls=[search_call]), _reply("done"), _reply(json.dumps(EXTRACTED))])
    return price_lookup.lookup_prices(provider, plan, country, client=groq, tools=FakeSearch(), model=MODEL,
                                      fetch=lambda url, allowed: OFFICIAL_PAGE)


def fake_recommend(items, as_of, *, includes_all_subscriptions=False):
    groq = FakeGroq([_reply(json.dumps(RECOMMENDATIONS))])
    fake_recommend.groq = groq  # type: ignore[attr-defined]
    return recommendation_agent.generate(items, as_of, client=groq, model=MODEL,
                                         includes_all_subscriptions=includes_all_subscriptions)


@pytest.fixture
def client(monkeypatch) -> TestClient:
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(prices=fake_lookup, recommender=fake_recommend))


def load(name: str):
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def manifest() -> dict:
    return load("manifest.json")


def pairs() -> list[tuple[str, str, str]]:
    return [(f["endpoint"].split(" ", 1)[1], f["file"], f["response"])
            for f in manifest()["fixtures"] if f["kind"] == "request" and "response" in f]


# ---- the manifest lists every fixture ----------------------------------------------------------------

def test_the_manifest_lists_exactly_the_fixture_files():
    on_disk = {p.relative_to(CONTRACTS).as_posix() for p in CONTRACTS.rglob("*.json")} - {"manifest.json"}
    listed = {f["file"] for f in manifest()["fixtures"]}
    assert listed == on_disk
    assert manifest()["schema_version"] == "ai-api-v1" and manifest()["synthetic"] is True


def test_every_fixture_is_plain_utf8_json():
    for path in CONTRACTS.rglob("*.json"):
        json.loads(path.read_bytes().decode("utf-8"))  # strict: no comments, no BOM, no trailing commas


# ---- requests are valid, responses are the real output ----------------------------------------------

@pytest.mark.parametrize(("path", "request_file", "response_file"), pairs())
def test_each_response_fixture_is_what_the_route_returns(client, path, request_file, response_file):
    response = client.post(path, json=load(request_file), headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 200, response.text
    body = response.json()
    if body.get("agent"):
        assert isinstance(body["agent"]["latency_ms"], int) and body["agent"]["latency_ms"] >= 0
        body["agent"]["latency_ms"] = 0
    target = CONTRACTS / response_file
    if REGENERATE:
        target.write_text(json.dumps(body, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    assert body == load(response_file), f"{response_file} differs from the live output (contract change?)"


def test_request_and_response_fixtures_match_the_pydantic_models():
    LookupRequest.model_validate(load("research-lookup/request.json"))
    LookupRequest.model_validate(load("research-lookup/request-unsupported-provider.json"))
    LookupResponse.model_validate(load("research-lookup/response-completed.json"))
    LookupResponse.model_validate(load("research-lookup/response-provider-not-supported.json"))
    for name in ("request-whole-set.json", "request-follow-up-batch.json"):
        recommendation_wire.RecommendationGenerateRequest.model_validate(load(f"recommendations-generate/{name}"))
    recommendation_wire.RecommendationGenerateResponse.model_validate(
        load("recommendations-generate/response-whole-set.json"))


def test_the_completed_lookup_shows_one_verified_price_and_one_dropped_claim():
    body = load("research-lookup/response-completed.json")
    assert body["status"] == "COMPLETED"
    assert [(f["plan"], f["amount"], f["verified"]) for f in body["findings"]] == [("Standard", "80", True)]
    assert body["dropped"] == ["QUOTE_NOT_IN_RESULTS"]


def test_the_whole_set_response_shows_both_item_outcomes():
    items = load("recommendations-generate/response-whole-set.json")["items"]
    assert [i["status"] for i in items] == ["VALIDATED", "REJECTED"]
    request_ids = [i["subscription_id"] for i in load("recommendations-generate/request-whole-set.json")["items"]]
    assert [i["subscription_id"] for i in items] == request_ids  # request order, the backend's own ids


def test_the_whole_set_request_gives_the_model_a_total_and_the_batch_does_not(client):
    def total_sent(request_file: str):
        response = client.post("/v1/recommendations/generate", json=load(request_file), headers={TOKEN_HEADER: TOKEN})
        assert response.status_code == 200
        content = fake_recommend.groq.requests[0]["messages"][1]["content"]  # type: ignore[attr-defined]
        facts = json.loads(content.split("\n", 1)[1].rsplit("\n", 1)[0])
        return [f["monthly_total_same_currency"] for f in facts]

    assert total_sent("recommendations-generate/request-whole-set.json")[0] == {
        "amount": "209.00", "currency": "MAD", "subscriptions_counted": 2}
    assert total_sent("recommendations-generate/request-follow-up-batch.json") == [None]


def test_no_backend_id_reaches_the_model(client):
    request = load("recommendations-generate/request-whole-set.json")
    client.post("/v1/recommendations/generate", json=request, headers={TOKEN_HEADER: TOKEN})
    sent = json.dumps(fake_recommend.groq.requests[0]["messages"])  # type: ignore[attr-defined]
    assert "00000000-0000-4000-8000" not in sent and "recommendation:analysis" not in sent


# ---- no personal data, no secrets --------------------------------------------------------------------

UUID = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")


def test_fixtures_hold_no_personal_data_or_secrets():
    for path in CONTRACTS.rglob("*"):
        if not path.is_file():
            continue
        text = path.read_text(encoding="utf-8")
        name = path.relative_to(CONTRACTS).as_posix()
        assert "@" not in text, f"{name}: looks like an e-mail address"
        assert not re.search(r"\b(?:sk|gsk|exa)[-_][A-Za-z0-9]{8,}", text), f"{name}: looks like an API key"
        assert not re.search(r"(?i)bearer\s+[A-Za-z0-9._-]{8,}", text), f"{name}: looks like a token"
        for uuid in UUID.findall(text):  # only obviously synthetic ids
            assert uuid.startswith("00000000-0000-4000-8000-"), f"{name}: {uuid} is not a synthetic id"
        without_ids = re.sub(r"00000000-0000-4000-8000(?:-[0-9a-f]{0,12})?", "", UUID.sub("", text))
        assert not re.search(r"\b(?:\d[ -]?){9,}\b", without_ids), f"{name}: looks like a phone or card number"


# ---- error codes: errors.json and the code agree ------------------------------------------------------

def _codes(endpoint: str, status: int) -> set[str]:
    return {e["detail"] for e in load("errors.json")["endpoints"][endpoint] if e["status"] == status and "detail" in e}


def _raised_in(module: str) -> set[str]:
    text = (SOURCE / module).read_text(encoding="utf-8")
    return set(re.findall(r'"((?:LLM|SEARCH)_[A-Z_]+)"', text))


def test_every_listed_code_exists_in_the_service():
    source = " ".join(p.read_text(encoding="utf-8") for p in SOURCE.rglob("*.py"))
    for endpoint in load("errors.json")["endpoints"]:
        for entry in load("errors.json")["endpoints"][endpoint]:
            code = entry.get("detail")
            if code:
                assert f'"{code}"' in source, f"{endpoint}: {code} is listed but never raised"
                assert re.fullmatch(r"[A-Z0-9_]{1,60}", code)  # the backend's safe-code format


def test_every_code_the_agents_raise_is_listed():
    lookup_503 = _codes("POST /v1/research/lookup", 503)
    assert _raised_in("agents/price_lookup.py") | {price_lookup.DEADLINE_EXCEEDED} <= lookup_503
    assert _raised_in("agents/recommendation.py") <= _codes("POST /v1/recommendations/generate", 503)
