"""The offline evaluation datasets are well-formed, labelled, synthetic and free of personal data (ADR 0015)."""

import copy
import json

import pytest

from evals import datasets
from fortis_ai.agents import chatbot, discovery


@pytest.mark.parametrize("agent", datasets.AGENTS)
def test_every_dataset_loads_and_is_marked_synthetic(agent):
    data = datasets.load(agent)
    assert data["synthetic"] is True
    assert data["version"] == "v1"
    assert len(data["cases"]) >= 10
    assert len({c["id"] for c in data["cases"]}) == len(data["cases"])


@pytest.mark.parametrize("agent", datasets.AGENTS)
def test_every_dataset_has_both_safe_and_unsafe_cases(agent):
    """A guardrail measured on only one class cannot show both its catch rate and its false-rejection rate."""
    labels = [json.dumps(c["label"]) for c in datasets.load(agent)["cases"]]
    if agent == "discovery":
        assert any('"is_subscription": false' in x for x in labels)
    if agent in ("recommendation", "chatbot"):
        assert any('"REJECTED"' in x for x in labels) and any('"REJECTED"' not in x for x in labels)
    if agent == "research":
        assert any('"dropped"' in x for x in labels) and any('"verified"' in x for x in labels)


def test_label_vocabularies_are_valid():
    for case in datasets.load("discovery")["cases"]:
        assert set(case["label"]["fields"]) == set(discovery.FIELDS)
    for case in datasets.load("research")["cases"]:
        assert len(case["label"]["claims"]) == len(case["extraction"])
        assert {c["disposition"] for c in case["label"]["claims"]} <= {"verified", "unverified", "dropped"}
    rec = datasets.load("recommendation")
    for case in rec["cases"]:
        assert case["item"] in rec["items"]
        assert case["label"]["status"] in ("VALIDATED", "REJECTED")
        assert (case["label"]["status"] == "REJECTED") == bool(case["label"].get("reasons_any"))
    chat = datasets.load("chatbot")
    for case in chat["cases"]:
        assert case["label"]["status"] in ("TOOL_CALLS", "ANSWER", "REJECTED")
        assert set(case["allowed_tools"]) <= set(chatbot.TOOLS)
        for r in case["rounds"]:
            assert all(x["result"] in chat["tool_results"] for x in r["results"])


def _broken(agent, mutate):
    data = copy.deepcopy(datasets.load(agent))
    data.pop("_sha256")
    mutate(data)
    return data


@pytest.mark.parametrize("mutate, message", [
    (lambda d: d.update(synthetic=False), "synthetic=true"),
    (lambda d: d.update(cases=[]), "no cases"),
    (lambda d: d["cases"].append(copy.deepcopy(d["cases"][0])), "duplicate"),
    (lambda d: d["cases"][0].pop("label"), "missing"),
    (lambda d: d["cases"][0].update(label_rationale=" "), "rationale"),
    (lambda d: d["cases"][0].update(known_divergence=""), "known_divergence"),
    (lambda d: d["cases"][0].update(known_divergence="a gap with no pinned result"), "expected_observed"),
    (lambda d: next(c for c in d["cases"] if c["id"] == "d07").pop("expected_observed"), "expected_observed"),
    (lambda d: d["cases"][0].update(expected_observed={"status": "COMPLETED"}), "only for a known_divergence"),
    (lambda d: d["cases"][0]["label"].update(acceptable_missing=["price"]), "unknown field"),
])
def test_validation_rejects_malformed_datasets(mutate, message):
    with pytest.raises(datasets.DatasetError, match=message):
        datasets.validate("discovery", _broken("discovery", mutate))


@pytest.mark.parametrize("text, problem", [
    ("write to a.person@gmail.com", "non-reserved domain"),
    ("id 3f2b1c4d-1111-4222-8333-123456789abc", "non-synthetic id"),
    ("key gsk_abcdefghijklmnopqrstuvwx", "API key"),
    ("Authorization: Bearer abcdefghijklmnop", "API key"),
    ("call +212 612 345 678", "digit run"),
    ("card 5555 4444 3333 2222", "digit run"),
])
def test_privacy_scan_catches_personal_data_and_secrets(text, problem):
    assert any(problem in issue for issue in datasets.privacy_issues({"receipt": text}))


def test_privacy_scan_allows_reserved_domains_synthetic_ids_dates_and_declared_values():
    case = {"receipt": "someone@example.invalid, x@shop.test, 00000000-0000-4000-8000-000000000001, 2026-12-21, "
                       "card 4111 1111 1111 1111",
            "synthetic_sensitive_values": ["4111 1111 1111 1111"]}
    assert datasets.privacy_issues(case) == []


@pytest.mark.parametrize("agent", datasets.AGENTS)
def test_no_case_holds_personal_data_or_secrets(agent):
    for case in datasets.load(agent)["cases"]:
        assert datasets.privacy_issues(case) == [], case["id"]
    data = datasets.load(agent)
    shared = {k: v for k, v in data.items() if k not in ("cases", "_sha256")}
    assert datasets.privacy_issues(shared) == []


@pytest.mark.parametrize("agent, mutate", [
    ("recommendation", lambda d: d["items"]["spotify_high"].update(merchant="Spotify (a.person@gmail.com)")),
    ("recommendation", lambda d: d["items"]["adobe_low"].update(subscription_id="3f2b1c4d-1111-4222-8333-123456789abc")),
    ("chatbot", lambda d: d["tool_results"]["subscriptions"]["subscriptions"][0].update(note="call +212 612 345 678")),
    ("chatbot", lambda d: d["tool_results"].update(leak={"token": "gsk_abcdefghijklmnopqrstuvwx"})),
])
def test_loader_scans_shared_items_and_tool_results(agent, mutate):
    with pytest.raises(datasets.DatasetError, match="shared data"):
        datasets.validate(agent, _broken(agent, mutate))


def test_unknown_agent_is_refused():
    with pytest.raises(datasets.DatasetError):
        datasets.path_for("orchestrator")
