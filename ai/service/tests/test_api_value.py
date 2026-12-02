"""POST /v1/value/assess: the JSON contract around the DRAFT value policy. Synthetic data only."""

from __future__ import annotations

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402

TOKEN = "test-token-123"
PRICE = {"amount": "79.99", "currency": "MAD", "billing_cycle": "MONTHLY"}


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(extractor=lambda _text: None))


def answers(**overrides) -> dict:
    q = {"response_id": "q-1", "questionnaire_version": "questionnaire-v1", "importance": 5, "satisfaction": 4,
         "affordability": "MANAGEABLE", "replaceability": "HARD", "purpose": "PERSONAL"}
    q.update(overrides)
    return q


def post(client, items, token=TOKEN):
    return client.post("/v1/value/assess", headers={TOKEN_HEADER: token},
                       json={"schema_version": "ai-api-v1", "request_id": "value:req-1", "items": items})


def one(client, item) -> dict:
    response = post(client, [item])
    assert response.status_code == 200, response.text
    return response.json()["assessments"][0]


def test_strong_answers_give_a_provisional_draft_high(client):
    result = one(client, {"subscription_id": "sub-1", "price": PRICE, "questionnaire": answers()})
    assert result["level"] == "HIGH" and result["evidence_quality"] == "PARTIAL"
    assert result["usage_missing"] is True and result["provisional"] is True
    assert result["policy_version"] == "value-v1-draft" and result["policy_status"] == "DRAFT"
    assert "POLICY_DRAFT" in result["reasons"] and "STRONG_DECLARED_VALUE" in result["reasons"]
    assert result["financial"]["monthly_equivalent_display"] == "79.99"


def test_without_answers_it_is_insufficient_evidence(client):
    result = one(client, {"subscription_id": "sub-1", "price": PRICE})
    assert result["level"] == "INSUFFICIENT_EVIDENCE" and result["evidence_quality"] == "INSUFFICIENT"
    assert "QUESTIONNAIRE_MISSING" in result["reasons"]


def test_an_unknown_cost_is_insufficient_evidence_never_zero(client):
    result = one(client, {"subscription_id": "sub-1", "price": {"amount": None}, "questionnaire": answers()})
    assert result["level"] == "INSUFFICIENT_EVIDENCE" and "COST_UNAVAILABLE" in result["reasons"]
    assert result["financial"]["monthly_equivalent_display"] is None


def test_an_invalid_price_means_no_cost(client):
    result = one(client, {"subscription_id": "sub-1", "price": {"amount": "-1", "currency": "MAD"}, "questionnaire": answers()})
    assert result["level"] == "INSUFFICIENT_EVIDENCE" and result["financial"] is None


def test_weak_answers_without_usage_are_moderate_never_low(client):
    weak = answers(importance=1, satisfaction=1, affordability="UNAFFORDABLE", replaceability="EASY")
    result = one(client, {"subscription_id": "sub-1", "price": PRICE, "questionnaire": weak})
    assert result["level"] == "MODERATE"  # LOW needs verified zero usage, which we never send yet
    assert "LOW_DECLARED_VALUE" in result["reasons"] and "BUDGET_STRAIN" in result["reasons"]


@pytest.mark.parametrize("bad", [{"importance": 7}, {"affordability": "CHEAP"}])
def test_invalid_answers_are_422_without_echo(client, bad):
    response = post(client, [{"subscription_id": "sub-1", "price": PRICE, "questionnaire": answers(**bad)}])
    assert response.status_code == 422
    assert "CHEAP" not in response.text


def test_notes_are_not_accepted_at_all(client):
    response = post(client, [{"subscription_id": "sub-1", "price": PRICE, "questionnaire": answers(notes="private")}])
    assert response.status_code == 422 and "private" not in response.text


def test_requires_the_service_token(client):
    assert post(client, [], token="wrong").status_code == 401
