"""POST /v1/analysis/run: the JSON contract around the existing analyzers. Synthetic data only."""

from __future__ import annotations

import pytest

pytest.importorskip("fastapi")
from fastapi.testclient import TestClient  # noqa: E402

from fortis_ai.api.app import TOKEN_HEADER, create_app  # noqa: E402

TOKEN = "test-token-123"
ZONE = "Africa/Casablanca"


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("FORTIS_AI_SERVICE_TOKEN", TOKEN)
    return TestClient(create_app(extractor=lambda _text: None))


def body(**overrides) -> dict:
    payload = {
        "schema_version": "ai-api-v1",
        "request_id": "analysis:req-1",
        "user_ref": "user-0001",
        "as_of": "2026-12-18",
        "time_zone": ZONE,
        "prices": [
            {"subscription_id": "sub-canva", "amount": "110.00", "currency": "MAD", "billing_cycle": "MONTHLY"},
            {"subscription_id": "sub-cloud", "amount": "1200.00", "currency": "MAD", "billing_cycle": "YEARLY"},
            {"subscription_id": "sub-unknown", "amount": None, "currency": None, "billing_cycle": "UNKNOWN"},
        ],
        "monitoring": {
            "preferences": {"preference_version": "defaults-v1", "time_zone": ZONE,
                            "renewal_lead_days": [7, 3], "trial_lead_days": [3]},
            "schedules": [
                {"subscription_id": "sub-canva", "state": "LIKELY", "next_renewal_on": "2026-12-21",
                 "renewal_date_basis": "STATED_ON_EVIDENCE", "evidence_refs": ["ev-1"]},
                {"subscription_id": "sub-cloud", "state": "LIKELY"},
                {"subscription_id": "sub-unknown", "state": "LIKELY"},
            ],
            "history": [],
        },
    }
    payload.update(overrides)
    return payload


def post(client, payload, token=TOKEN):
    return client.post("/v1/analysis/run", json=payload, headers={TOKEN_HEADER: token})


def test_financial_keeps_the_original_and_sends_money_as_strings(client):
    response = post(client, body())
    assert response.status_code == 200
    data = response.json()
    assert data["schema_version"] == "ai-api-v1" and data["request_id"] == "analysis:req-1"
    items = {i["subscription_id"]: i for i in data["financial"]["items"]}
    assert items["sub-canva"]["monthly_equivalent"] == "110.00" and items["sub-canva"]["annual_equivalent_display"] == "1320.00"
    assert items["sub-cloud"]["original_amount"] == "1200.00" and items["sub-cloud"]["monthly_equivalent_display"] == "100.00"
    unknown = items["sub-unknown"]
    assert unknown["status"] == "UNKNOWN_AMOUNT" and unknown["monthly_equivalent"] is None  # unknown, never 0
    assert data["financial"]["totals_complete"] is False and data["financial"]["excluded_unknown"] == 1
    assert data["financial"]["totals"] == [{
        "currency": "MAD", "monthly_total": "210.00", "monthly_total_display": "210.00",
        "annual_total": "2520.00", "annual_total_display": "2520.00", "subscription_count": 2,
    }]


def test_a_stated_renewal_date_gives_a_due_reminder_and_unknown_dates_give_none(client):
    data = post(client, body()).json()
    assert data["monitoring"]["status"] == "SUCCEEDED"
    [candidate] = data["monitoring"]["candidates"]
    assert candidate["subscription_id"] == "sub-canva" and candidate["kind"] == "RENEWAL_UPCOMING"
    assert candidate["target_date"] == "2026-12-21" and candidate["lead_days"] == 3
    assert candidate["date_basis"] == "STATED_ON_EVIDENCE" and candidate["dedup_key"]
    outcomes = {s["subscription_id"]: s["outcome"] for s in data["monitoring"]["statuses"]}
    assert outcomes["sub-cloud"] == "NO_DATE" and outcomes["sub-unknown"] == "NO_DATE"


def test_too_early_means_scheduled_later_with_a_next_check_date(client):
    data = post(client, body(as_of="2026-12-02")).json()
    assert data["monitoring"]["candidates"] == []
    canva = next(s for s in data["monitoring"]["statuses"] if s["subscription_id"] == "sub-canva")
    assert canva["outcome"] == "SCHEDULED_LATER" and canva["next_check_on"] == "2026-12-14"


def test_history_prevents_a_repeat(client):
    payload = body()
    payload["monitoring"]["history"] = [{"subscription_id": "sub-canva", "kind": "RENEWAL_UPCOMING",
                                         "target_date": "2026-12-21", "lead_days": 3, "delivery_status": "QUEUED"}]
    data = post(client, payload).json()
    assert data["monitoring"]["candidates"] == []


def test_a_changed_date_supersedes_the_queued_reminder(client):
    payload = body()
    payload["monitoring"]["history"] = [{"subscription_id": "sub-canva", "kind": "RENEWAL_UPCOMING",
                                         "target_date": "2026-12-28", "lead_days": 7, "delivery_status": "QUEUED"}]
    data = post(client, payload).json()
    [superseded] = data["monitoring"]["superseded"]
    assert superseded["target_date"] == "2026-12-28" and superseded["reason"] == "TARGET_DATE_CHANGED"


@pytest.mark.parametrize("change", [
    {"time_zone": "Mars/Olympus"},                     # analyzer validation -> stable code
    {"prices": [{"subscription_id": "a", "amount": "1", "currency": "MAD"},
                {"subscription_id": "a", "amount": "2", "currency": "MAD"}]},  # duplicate ids
])
def test_domain_validation_errors_are_422_with_a_code_only(client, change):
    response = post(client, body(**change))
    assert response.status_code == 422
    assert response.json() == {"detail": "INVALID_ANALYSIS_REQUEST"}


def test_schema_errors_do_not_echo_the_input(client):
    response = post(client, body(user_ref="private value with spaces"))
    assert response.status_code == 422
    assert "private value" not in response.text
    assert response.json()["detail"] == "INVALID_REQUEST"


def test_an_invalid_price_is_reported_per_item(client):
    payload = body(prices=[{"subscription_id": "sub-canva", "amount": "-5", "currency": "MAD", "billing_cycle": "MONTHLY"}])
    data = post(client, payload).json()
    assert data["status"] == "PARTIAL"
    [item] = data["financial"]["items"]
    assert item["status"] == "INVALID" and item["error_code"] == "INVALID_PRICE_INPUT"


def test_requires_the_service_token(client):
    assert post(client, body(), token="wrong").status_code == 401
