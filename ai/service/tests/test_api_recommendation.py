"""POST /v1/recommendations/generate (ADR 0012) with a fake Groq client: no network, no real key."""

from __future__ import annotations

import copy
import json
from types import SimpleNamespace

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents import recommendation as agent  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402
from fortis_ai.config import MissingCredentialError  # noqa: E402

TOKEN = "test-token-123"
CANVA_ID = "0b6f1c3e-1111-4a2b-9c3d-123456789abc"
NETFLIX_ID = "7d2e9a10-2222-4b3c-8d4e-abcdefabcdef"
PATH = "/v1/recommendations/generate"

# The request Spring Boot will send (the contract for the backend; keep in step with ADR 0012).
BODY = {
    "schema_version": "ai-api-v1",
    "request_id": "recommendation:analysis:42",
    "as_of": "2026-12-06",
    "items": [
        {
            "subscription_id": CANVA_ID,
            "merchant": "Canva",
            "plan": "Pro",
            "state": "CONFIRMED_BILLING",
            "price": {"amount": "110.0000", "currency": "MAD", "billing_cycle": "MONTHLY"},
            "assessment": {"level": "MODERATE", "evidence_quality": "PARTIAL", "provisional": True,
                           "usage_missing": True, "policy_version": "value-v1-draft",
                           "reasons": ["POLICY_DRAFT", "USAGE_MISSING", "MIXED_VALUE_SIGNALS"]},
            "questionnaire": {"response_id": "5a1d0c2e-3333-4c4d-9e5f-0123456789ab", "questionnaire_version": "q-v1",
                              "importance": 3, "satisfaction": 2, "affordability": "STRETCH",
                              "replaceability": "EASY", "purpose": "WORK"},
            "renewal": {"next_renewal": "2026-12-21", "basis": "STATED_ON_EVIDENCE"},
            "price_check": {"result": "YOU_PAY_MORE", "official_plan": "Canva Pro", "official_amount": "99.00",
                            "currency": "MAD", "billing_cycle": "MONTHLY", "difference": "11.00",
                            "source_domain": "canva.com", "checked_on": "2026-12-01"},
            "usage": None,
        },
        {
            "subscription_id": NETFLIX_ID,
            "merchant": "Netflix",
            "plan": None,
            "state": "LIKELY",
            "price": {"amount": "99.00", "currency": "MAD", "billing_cycle": "MONTHLY"},
            "assessment": {"level": "INSUFFICIENT_EVIDENCE", "evidence_quality": "INSUFFICIENT", "provisional": False,
                           "usage_missing": True, "policy_version": "value-v1-draft",
                           "reasons": ["POLICY_DRAFT", "QUESTIONNAIRE_MISSING", "USAGE_MISSING"]},
        },
    ],
}

MODEL_REPLY = {"recommendations": [
    {"item": "s1", "action": "REVIEW",
     "explanation": "You pay 110.00 MAD a month for Canva Pro, 11.00 MAD more than the official price on canva.com "
                    "checked on 2026-12-01. It renews on 2026-12-21, so it may be worth a look before then.",
     "facts_used": ["COST", "PRICE_CHECK", "RENEWAL"]},
    {"item": "s2", "action": "KEEP",
     "explanation": "Netflix costs 99.00 MAD per month. You told us it is great value.",  # no answers: rejected
     "facts_used": ["COST"]},
]}

# What the backend receives for that request.
EXPECTED = {
    "schema_version": "ai-api-v1",
    "request_id": "recommendation:analysis:42",
    "rules_version": "recommendation-rules-v1",
    "items": [
        {"subscription_id": CANVA_ID, "status": "VALIDATED", "action": "REVIEW",
         "explanation": MODEL_REPLY["recommendations"][0]["explanation"],
         "facts_used": ["COST", "PRICE_CHECK", "RENEWAL"], "allowed_actions": ["KEEP", "REVIEW"],
         "rejection_reasons": []},
        {"subscription_id": NETFLIX_ID, "status": "REJECTED", "action": None, "explanation": None,
         "facts_used": [], "allowed_actions": ["KEEP"],
         "rejection_reasons": ["ANSWERS_CLAIM_WITHOUT_ANSWERS", "CONTRADICTS_VALUE_LEVEL", "UNCERTAINTY_NOT_STATED"]},
    ],
    "agent": {"model_id": "openai/gpt-oss-120b", "prompt_version": "recommendation-prompt-v1",
              "agent_version": "recommendation-agent-0.1.0"},
}


class FakeGroq:
    def __init__(self, reply: dict | str):
        content = reply if isinstance(reply, str) else json.dumps(reply)
        self.requests: list[dict] = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))
        self._answer = SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content))])

    def _create(self, **request):
        self.requests.append(request)
        return self._answer


def app_with(groq: FakeGroq | None = None, error: Exception | None = None) -> TestClient:
    def recommender(items, as_of, *, includes_all_subscriptions=False):
        if error:
            raise error
        return agent.generate(items, as_of, client=groq, model="openai/gpt-oss-120b",
                              includes_all_subscriptions=includes_all_subscriptions)

    return TestClient(create_app(recommender=recommender))


@pytest.fixture(autouse=True)
def token(monkeypatch):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)


def post(client: TestClient, body: dict | None = None, headers: dict | None = None):
    return client.post(PATH, json=BODY if body is None else body,
                       headers={TOKEN_HEADER: TOKEN} if headers is None else headers)


def test_the_versioned_contract_per_item():
    groq = FakeGroq(MODEL_REPLY)
    response = post(app_with(groq))
    assert response.status_code == 200
    body = response.json()
    assert body["agent"].pop("latency_ms") >= 0
    assert body == EXPECTED
    # Groq saw neither the subscription ids nor the questionnaire response id.
    sent = json.dumps(groq.requests[0]["messages"])
    assert CANVA_ID not in sent and NETFLIX_ID not in sent and "5a1d0c2e" not in sent


@pytest.mark.parametrize("headers", [{}, {TOKEN_HEADER: "wrong"}])
def test_a_missing_or_wrong_token_is_401(headers):
    assert post(app_with(FakeGroq(MODEL_REPLY)), headers=headers).status_code == 401


def test_without_a_configured_token_everything_is_refused(monkeypatch):
    monkeypatch.delenv("FORTIS_AI_SERVICE_TOKEN", raising=False)
    monkeypatch.setattr("fortis_ai.api.app.load_env", lambda: None)  # do not read the developer's .env
    assert post(app_with(FakeGroq(MODEL_REPLY)), headers={TOKEN_HEADER: "anything"}).status_code == 503


def changed(path: list, value) -> dict:
    body = copy.deepcopy(BODY)
    target = body
    for key in path[:-1]:
        target = target[key]
    target[path[-1]] = value
    return body


@pytest.mark.parametrize(("path", "value"), [
    (["schema_version"], "ai-api-v2"),
    (["items"], []),
    (["items"], [BODY["items"][0]] * (agent.MAX_ITEMS + 1)),
    (["items", 1, "subscription_id"], CANVA_ID),  # duplicate
    (["items", 0, "subscription_id"], "not an id!"),
    (["items", 0, "assessment", "level"], "VERY_HIGH"),
    (["items", 0, "assessment", "reasons"], ["MADE_UP_REASON"]),
    (["items", 0, "state"], "ACTIVE"),
    (["items", 0, "renewal", "basis"], "GUESSED"),
    (["items", 0, "price_check", "result"], "NOT_COMPARABLE"),
    (["items", 0, "price_check", "currency"], "EUR"),  # differs from the price
    (["items", 0, "price_check", "source_domain"], "https://canva.com/pricing"),
    (["items", 0, "usage"], {"active_days": 40, "window_days": 30, "coverage": "PARTIAL"}),
    (["items", 0, "questionnaire", "notes"], "private"),  # notes are not part of the contract
    (["items", 0, "user_id"], "someone"),
])
def test_invalid_requests_are_422_without_echoing_the_input(path, value):
    response = post(app_with(FakeGroq(MODEL_REPLY)), changed(path, value))
    assert response.status_code == 422
    text = response.text
    assert response.json()["detail"] == "INVALID_REQUEST"
    for secret in ("Canva", "private", "someone", "canva.com/pricing"):
        assert secret not in text


def test_a_price_the_financial_analyzer_refuses_is_422_with_a_code():
    body = changed(["items", 0, "price"], {"amount": "110.00", "currency": None, "billing_cycle": "MONTHLY"})
    body["items"][0]["price_check"] = None
    response = post(app_with(FakeGroq(MODEL_REPLY)), body)
    assert response.status_code == 422 and response.json() == {"detail": "INVALID_RECOMMENDATION_REQUEST"}


@pytest.mark.parametrize(("error", "code"), [
    (agent.RecommendationUnavailable("LLM_CALL_FAILED"), "LLM_CALL_FAILED"),
    (agent.RecommendationUnavailable("LLM_INVALID_OUTPUT"), "LLM_INVALID_OUTPUT"),
    (MissingCredentialError("GROQ_API_KEY is not set."), "LLM_NOT_CONFIGURED"),
])
def test_an_unavailable_model_is_503_with_a_stable_code(error, code):
    response = post(app_with(error=error))
    assert response.status_code == 503 and response.json() == {"detail": code}


def test_invalid_model_output_through_the_route_is_503():
    response = post(app_with(FakeGroq("not json")))
    assert response.status_code == 503 and response.json() == {"detail": "LLM_INVALID_OUTPUT"}


def test_logs_carry_codes_and_counts_never_text(caplog):
    caplog.set_level("INFO", logger="fortis_ai.api")
    post(app_with(FakeGroq(MODEL_REPLY)))
    logged = " ".join(r.getMessage() for r in caplog.records)
    assert "validated=1 rejected=1" in logged
    for secret in ("Canva", "Netflix", "110.00", CANVA_ID, "canva.com"):
        assert secret not in logged


# --- includes_all_subscriptions: totals only for a confirmed whole set ---------------------------------

def sent_facts(groq: FakeGroq) -> list[dict]:
    return json.loads(groq.requests[0]["messages"][1]["content"].split("\n", 1)[1].rsplit("\n", 1)[0])


def test_a_request_without_the_flag_is_still_accepted_and_gets_no_total():
    groq = FakeGroq(MODEL_REPLY)
    assert "includes_all_subscriptions" not in BODY  # the request shape supported before this field
    response = post(app_with(groq))
    assert response.status_code == 200
    assert [f["monthly_total_same_currency"] for f in sent_facts(groq)] == [None, None]


def test_a_confirmed_whole_set_gets_the_total():
    groq = FakeGroq(MODEL_REPLY)
    response = post(app_with(groq), {**BODY, "includes_all_subscriptions": True})
    assert response.status_code == 200
    # Canva 110.0000 + Netflix 99.00 MAD a month, both known.
    assert sent_facts(groq)[0]["monthly_total_same_currency"] == {
        "amount": "209.00", "currency": "MAD", "subscriptions_counted": 2}


def test_an_explicit_batch_gets_no_total():
    groq = FakeGroq(MODEL_REPLY)
    assert post(app_with(groq), {**BODY, "includes_all_subscriptions": False}).status_code == 200
    assert all(f["monthly_total_same_currency"] is None for f in sent_facts(groq))


@pytest.mark.parametrize("value", ["true", "yes", 1, 0, None, {"all": True}])
def test_the_flag_must_be_a_real_boolean(value):
    response = post(app_with(FakeGroq(MODEL_REPLY)), {**BODY, "includes_all_subscriptions": value})
    assert response.status_code == 422 and response.json()["detail"] == "INVALID_REQUEST"
