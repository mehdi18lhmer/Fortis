"""Private FastAPI endpoints with a fake extractor: no Groq, no network."""

from __future__ import annotations

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.agents.discovery import DiscoveryResult, DiscoveryUnavailable, ExtractedField  # noqa: E402
from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402
from fortis_ai.config import MissingCredentialError  # noqa: E402

TOKEN = "test-token-123"
BODY = {"schema_version": "ai-api-v1", "request_id": "req-1", "source_type": "PASTED_TEXT", "text": "Synthetic: Canva Pro 110.00 MAD"}


def completed(_text: str) -> DiscoveryResult:
    fields = {name: None for name in ("merchant", "plan", "amount", "currency", "billing_cycle", "renewal_date", "charge_date")}
    fields["merchant"] = ExtractedField("Canva", "Canva Pro")
    return DiscoveryResult("COMPLETED", fields, None, "openai/gpt-oss-120b", 12)


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(extractor=completed))


def test_health_needs_no_token_and_shows_no_data(client):
    response = client.get("/v1/health")
    assert response.status_code == 200
    assert response.json()["schema_version"] == "ai-api-v1"


def test_extract_returns_the_versioned_contract(client):
    response = client.post("/v1/discovery/extract", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 200
    body = response.json()
    assert body["schema_version"] == "ai-api-v1" and body["request_id"] == "req-1" and body["status"] == "COMPLETED"
    assert body["fields"]["merchant"] == {"value": "Canva", "quote": "Canva Pro"}
    assert body["fields"]["renewal_date"] is None
    assert body["agent"]["model_id"] == "openai/gpt-oss-120b" and body["agent"]["prompt_version"] == "discovery-prompt-v1"


@pytest.mark.parametrize("headers", [{}, {TOKEN_HEADER: "wrong"}])
def test_a_missing_or_wrong_token_is_401(client, headers):
    assert client.post("/v1/discovery/extract", json=BODY, headers=headers).status_code == 401


def test_without_a_configured_token_everything_is_refused(monkeypatch):
    monkeypatch.delenv("FORTIS_AI_SERVICE_TOKEN", raising=False)
    monkeypatch.setattr("fortis_ai.api.app.load_env", lambda: None)  # do not read the developer's .env
    app_client = TestClient(create_app(extractor=completed))
    assert app_client.post("/v1/discovery/extract", json=BODY, headers={TOKEN_HEADER: "anything"}).status_code == 503


@pytest.mark.parametrize("change", [
    {"schema_version": "ai-api-v2"},
    {"source_type": "BANK_FEED"},
    {"text": ""},
    {"text": "x" * 20_001},
    {"user_id": "someone"},  # unknown fields are refused: Python never takes a user id
])
def test_invalid_requests_are_422(client, change):
    response = client.post("/v1/discovery/extract", json={**BODY, **change}, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 422


@pytest.mark.parametrize("error, code", [
    (DiscoveryUnavailable("LLM_CALL_FAILED"), "LLM_CALL_FAILED"),
    (MissingCredentialError("GROQ_API_KEY is not set."), "LLM_NOT_CONFIGURED"),
])
def test_agent_failures_are_503_with_a_code(monkeypatch, error, code):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)

    def failing(_text):
        raise error

    response = TestClient(create_app(extractor=failing)).post("/v1/discovery/extract", json=BODY, headers={TOKEN_HEADER: TOKEN})
    assert response.status_code == 503
    assert response.json()["detail"] == code
    assert "Canva" not in response.text
