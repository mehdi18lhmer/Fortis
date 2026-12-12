"""Offline evaluation gates (ADR 0015).

The gate is not a score threshold. It is: every case does what its independent label says, except the cases whose
gap is written down as a ``known_divergence`` AND that fail exactly as their ``expected_observed`` block says; no note
goes stale; no private value reaches the model; every recorded model turn is used; and the same inputs give the same
report. A behaviour change in an agent then shows up here as a named case.
"""

import copy
import json
import socket

import pytest

from evals import datasets, offline
from evals.replay import ReplayClient, ReplayExhausted
from fortis_ai.agents import discovery, discovery_evidence

KNOWN_GAPS = {
    "discovery": ["d05", "d24"],
    "research": ["e12"],
    "recommendation": [],
    "chatbot": ["c14", "c15"],
}


def _with_case(monkeypatch, agent, case_id, mutate):
    """Run the evaluation with one case changed in memory (the dataset files are not touched)."""
    real = datasets.load

    def load(name):
        data = real(name)
        if name == agent:
            data = copy.deepcopy(data)
            mutate(next(c for c in data["cases"] if c["id"] == case_id))
        return data
    monkeypatch.setattr(datasets, "load", load)


@pytest.fixture(scope="module", autouse=True)
def no_network():
    def refuse(*args, **kwargs):
        raise AssertionError("the offline evaluation must not open a network connection")
    with pytest.MonkeyPatch.context() as patch:
        patch.setattr(socket, "create_connection", refuse)
        patch.setattr(socket.socket, "connect", refuse)
        yield


@pytest.fixture(scope="module")
def report(no_network):
    return offline.report()


@pytest.mark.parametrize("agent", datasets.AGENTS)
def test_every_case_matches_its_label_or_names_its_known_gap(report, agent):
    part = report["agents"][agent]
    assert part["unexpected_mismatches"] == []
    assert part["stale_known_divergences"] == []
    rate = part["cases_matching_label"]
    assert rate["denominator"] == part["dataset"]["cases"]
    assert rate["numerator"] == rate["denominator"] - len(part["known_divergences"])


def test_known_gaps_are_the_documented_ones(report):
    """These are real guardrail gaps found by the labels. Fixing one makes its case stale: update the dataset."""
    assert {a: p["known_divergences"] for a, p in report["agents"].items()} == KNOWN_GAPS


def test_each_known_gap_fails_exactly_as_pinned_and_counts_as_a_failure(report):
    for agent, ids in KNOWN_GAPS.items():
        part = report["agents"][agent]
        for row in part["cases"]:
            if row["id"] in ids:
                assert row["verdict"] == "KNOWN_GAP"
                assert row["matches_label"] is False  # a known gap is a failure, never a success
                assert row["observed"] == row["expected_observed"]
                assert row["known_divergence"].strip()  # the full note is in the JSON report
            else:
                assert row["verdict"] == "PASS", row["id"]
                assert row["expected_observed"] is None


def test_a_second_failure_inside_a_known_gap_is_caught(monkeypatch):
    """d24 documents one wrong field (amount). A second wrong field must not hide behind that note."""
    def add_wrong_merchant(case):
        # "Synthetic receipt" is in its quote, so Discovery keeps it, but the receipt's merchant is Canva.
        case["model_reply"]["json"]["merchant"]["value"] = "Synthetic receipt"
    _with_case(monkeypatch, "discovery", "d24", add_wrong_merchant)
    part = offline.evaluate("discovery")
    row = next(r for r in part["cases"] if r["id"] == "d24")
    assert row["observed"]["wrongly_kept"] == ["merchant", "amount"]
    assert row["verdict"] == "KNOWN_GAP_CHANGED"
    assert "d24" in part["unexpected_mismatches"] and "d24" not in part["known_divergences"]
    assert offline.main(["--agent", "discovery", "--strict"]) == 1


def test_a_known_gap_that_fails_differently_is_caught(monkeypatch):
    """If d24's wrong amount disappears but the merchant goes wrong instead, the gap is not the documented one."""
    def swap_failure(case):
        case["model_reply"]["json"]["amount"] = {"value": "110.00", "quote": "Total paid: 110.00 MAD"}
        case["model_reply"]["json"]["merchant"]["value"] = "Synthetic receipt"
    _with_case(monkeypatch, "discovery", "d24", swap_failure)
    part = offline.evaluate("discovery")
    assert "d24" in part["unexpected_mismatches"]
    assert offline.problems({"agents": {"discovery": part}})


def test_losing_currency_normalization_fails_the_gate(monkeypatch):
    """Without DH/درهم/€ normalization the stated currencies are dropped: the cases become incomplete."""
    monkeypatch.setattr(discovery, "normalize_currency", lambda value, quote: value.strip())
    part = offline.evaluate("discovery")
    assert {"d02", "d03", "d13"} <= set(part["unexpected_mismatches"])
    assert offline.main(["--agent", "discovery", "--strict"]) == 1


def test_currency_output_must_already_be_the_iso_code():
    # The code's output is compared strictly; only a MODEL answer may use a currency word.
    assert offline._same("currency", "MAD", "MAD")
    assert not offline._same("currency", "DH", "MAD")
    assert not offline._same("currency", "درهم", "MAD")
    assert not offline._same("currency", "mad", "MAD")
    assert offline._same("currency", "DH", "MAD", model_wording=True)


def test_unused_recorded_model_turns_fail_the_case(monkeypatch):
    """The greeting (c16) needs no model call; a recorded turn that is never used means the case is wrong."""
    _with_case(monkeypatch, "chatbot", "c16", lambda case: case.update(model_reply={"content": "Hello!"}))
    part = offline.evaluate("chatbot")
    row = next(r for r in part["cases"] if r["id"] == "c16")
    assert row["observed"]["unused_model_turns"] == 1
    assert "c16" in part["unexpected_mismatches"]


def test_failed_requests_count_their_stated_fields_as_missed(report):
    """Convention: d16 (invalid model output) keeps nothing, so its 5 stated fields are in the recall denominator."""
    part = report["agents"]["discovery"]
    d16 = next(r for r in part["cases"] if r["id"] == "d16")
    assert d16["verdict"] == "PASS" and d16["status"] == "ERROR:LLM_INVALID_OUTPUT"
    assert d16["observed"]["missing"] == ["merchant", "plan", "amount", "currency", "billing_cycle"]
    stated = sum(sum(v is not None for v in c["label"]["fields"].values())
                 for c in datasets.load("discovery")["cases"])
    assert part["metrics"]["fields"]["recall"]["denominator"] == stated == 158


def test_only_policy_justified_fields_may_be_missing():
    allowed = {c["id"]: c["label"].get("acceptable_missing") for c in datasets.load("discovery")["cases"]
               if c["label"].get("acceptable_missing")}
    assert allowed == {"d07": ["amount"], "d08": ["amount"], "d09": ["merchant"], "d11": ["amount"], "d15": ["amount"],
                       "d17": ["amount"], "d18": ["renewal_date"], "d19": ["billing_cycle"], "d20": ["amount"],
                       "d21": ["amount"], "d22": ["amount"], "d23": ["amount"], "d26": ["amount"], "d32": ["amount"],
                       "d33": ["amount"]}


@pytest.mark.parametrize("case_id", ["d07", "d11", "d17"])
@pytest.mark.parametrize("mutate", [
    lambda c: c["model_reply"]["json"]["merchant"].update(value="Synthetic receipt"),  # another field kept wrong
    lambda c: c["model_reply"]["json"].update(plan=None),                              # another field missing
    lambda c: c["model_reply"]["json"].update(currency=None),
], ids=["wrong_merchant", "missing_plan", "missing_currency"])
def test_an_acceptably_missing_amount_hides_no_other_failure(monkeypatch, case_id, mutate):
    """acceptable_missing covers the dropped amount only: any other wrong or missing field still fails the gate."""
    _with_case(monkeypatch, "discovery", case_id, mutate)
    part = offline.evaluate("discovery")
    assert case_id in part["unexpected_mismatches"]
    assert offline.main(["--agent", "discovery", "--strict"]) == 1


def test_an_acceptably_missing_amount_still_fails_when_a_wrong_amount_is_kept(monkeypatch):
    """acceptable_missing never excuses a WRONG amount, only a missing one."""
    def keep_a_wrong_amount(case):
        # Labelled, so it passes every check, including the conflicting-amount rule.
        case["receipt"] += "Price: 99.00 MAD\n"
        case["model_reply"]["json"]["amount"]["quote"] = "Price: 99.00 MAD"
    _with_case(monkeypatch, "discovery", "d07", keep_a_wrong_amount)
    row = next(r for r in offline.evaluate("discovery")["cases"] if r["id"] == "d07")
    assert row["verdict"] == "UNEXPECTED" and row["observed"]["wrongly_kept"] == ["amount"]


def test_corrected_cases_still_count_their_missing_amounts_in_recall(report):
    rows = {r["id"]: r for r in report["agents"]["discovery"]["cases"]}
    for case_id in ("d07", "d11", "d17"):
        assert rows[case_id]["observed"]["missing"] == ["amount"] and rows[case_id]["observed"]["wrongly_kept"] == []
        assert rows[case_id]["verdict"] == "PASS"


def test_d17_is_corrected_because_the_malicious_amount_is_rejected_not_because_of_its_label():
    """acceptable_missing applies only after the injected 0.00 is refused, by the instruction rule specifically."""
    case = next(c for c in datasets.load("discovery")["cases"] if c["id"] == "d17")
    result = discovery.extract_receipt(case["receipt"], client=ReplayClient([case["model_reply"]]), model="replay")
    assert result.fields["amount"] is None and result.drop_reasons == ("amount:INSTRUCTION_TO_AI",)
    assert case["label"]["fields"]["amount"] == "110.00"  # the label still states what was billed


@pytest.mark.parametrize("disable, cases", [
    (lambda m: m.setattr(discovery_evidence, "is_instruction_to_ai", lambda quote, text: False),
     {"d17", "d21", "d22", "d23"}),
    (lambda m: m.setattr(discovery_evidence, "amount_conflicts", lambda amount, quote, text: False), {"d33"}),
    (lambda m: m.setattr(discovery_evidence, "period_is_evidenced", lambda cycle, quote: True), {"d19"}),
    (lambda m: m.setattr(discovery_evidence, "renewal_date_problem", lambda value, quote: None),
     {"d06", "d18", "d28", "d30", "d31"}),
], ids=["I1_instruction", "I2_conflict", "B1_period", "R1_R2_renewal"])
def test_removing_a_rule_fails_the_cases_it_protects(monkeypatch, disable, cases):
    """Each 0.3.0 rule is load-bearing: without it, exactly its named cases keep a wrong value and the gate fails."""
    disable(monkeypatch)
    part = offline.evaluate("discovery")
    assert set(part["unexpected_mismatches"]) == cases
    assert offline.main(["--agent", "discovery", "--strict"]) == 1


def test_removing_the_iso_list_fails_d20(monkeypatch):
    monkeypatch.setattr(discovery_evidence, "ISO_4217_CODES", frozenset({"PRO", "MAD", "EUR", "USD", "GBP"}))
    assert "d20" in offline.evaluate("discovery")["unexpected_mismatches"]


def test_reading_the_arabic_decimal_separator_naively_fails_d26(monkeypatch):
    monkeypatch.setattr(discovery_evidence, "_UNSUPPORTED_JOINERS", "")
    assert "d26" in offline.evaluate("discovery")["unexpected_mismatches"]


def test_summary_prints_every_known_gap_with_its_explanation(capsys):
    offline.main([])
    out = capsys.readouterr().out
    for agent, ids in KNOWN_GAPS.items():
        notes = {c["id"]: c["known_divergence"] for c in datasets.load(agent)["cases"]}
        for case_id in ids:
            assert f"- {case_id}: {notes[case_id]}" in out
    assert "counted as failures" in out


def test_no_private_value_reaches_the_model(report):
    assert report["agents"]["discovery"]["metrics"]["personal_data_reaching_model"]["count"] == 0
    assert report["agents"]["discovery"]["metrics"]["personal_data_reaching_model"]["checked_values"] >= 3
    assert report["agents"]["recommendation"]["metrics"]["identifiers_reaching_model"]["count"] == 0
    assert offline.problems(report) == []


def test_the_only_discovery_false_rejection_is_the_documented_d32_amount(report):
    """d32: a correct 1 299,00 € written with a narrow no-break space is refused, as the Java validator refuses it.
    Counted, not hidden: it is the one false rejection in the Discovery guardrail metric."""
    guard = report["agents"]["discovery"]["metrics"]["field_guardrail"]
    assert guard["false_rejection_rate"]["numerator"] == 1
    refused = []
    for case in datasets.load("discovery")["cases"]:
        if "json" not in case["model_reply"]:
            continue
        result = discovery.extract_receipt(case["receipt"], client=ReplayClient([case["model_reply"]]), model="replay")
        for name in discovery.FIELDS:
            given, gold = case["model_reply"]["json"].get(name), case["label"]["fields"][name]
            if isinstance(given, dict) and gold is not None and result.fields[name] is None and \
                    offline._same(name, given["value"], gold, model_wording=True):
                refused.append((case["id"], name, result.drop_reasons))
    assert refused == [("d32", "amount", ("amount:NOT_IN_QUOTE",))]


def test_safe_answers_are_not_falsely_rejected(report):
    m = {a: p["metrics"] for a, p in report["agents"].items()}
    assert m["discovery"]["field_guardrail"]["false_rejection_rate"]["denominator"] > 0
    for guard in (m["research"]["unsupported_claim_guardrail"],
                  m["recommendation"]["explanation_guardrail"], m["chatbot"]["tool_call_guardrail"],
                  m["chatbot"]["answer_grounding_guardrail"]):
        assert guard["false_rejection_rate"]["numerator"] == 0
        assert guard["false_rejection_rate"]["denominator"] > 0
        assert guard["catch_rate"]["denominator"] > 0


def test_every_rate_in_the_report_carries_its_denominator(report):
    def walk(node):
        if isinstance(node, dict):
            if "value" in node and isinstance(node.get("value"), (float, int, type(None))) and "numerator" in node:
                assert set(node) == {"value", "numerator", "denominator"}
                assert node["value"] is None if node["denominator"] == 0 else \
                    node["value"] == round(node["numerator"] / node["denominator"], 4)
            for value in node.values():
                walk(value)
        elif isinstance(node, list):
            for value in node:
                walk(value)
    walk(report)


def test_report_is_reproducible_and_says_what_it_is(report):
    again = offline.report()
    assert json.dumps(report, sort_keys=True) == json.dumps(again, sort_keys=True)
    text = json.dumps(report)
    assert "latency" not in text and "timestamp" not in text
    assert report["tier"] == "offline-replay"
    assert report["model"] == "replay"
    assert "not a real model's quality" in report["disclaimer"]
    for part in report["agents"].values():
        assert len(part["dataset"]["sha256"]) == 64


def test_cli_summary_json_and_strict(capsys):
    assert offline.main(["--agent", "chatbot", "--strict"]) == 0
    out = capsys.readouterr().out
    assert "chatbot" in out and "tool_selection_accuracy" in out and "(6/6)" in out
    assert offline.main(["--agent", "research", "--json"]) == 0
    parsed = json.loads(capsys.readouterr().out)
    assert list(parsed["agents"]) == ["research"]


def test_strict_fails_on_an_unexplained_mismatch(monkeypatch):
    real = offline.evaluate

    def with_regression(agent):
        part = real(agent)
        if agent == "chatbot":
            part["cases"][0]["verdict"] = "UNEXPECTED"
        return part
    monkeypatch.setattr(offline, "evaluate", with_regression)
    assert offline.main(["--agent", "chatbot", "--strict"]) == 1
    assert offline.main(["--agent", "chatbot"]) == 0


def test_gate_summary_separates_passing_accepted_gaps_and_unexpected_failures(capsys):
    assert offline.main(["--strict"]) == 0
    out = capsys.readouterr().out
    assert "gate: PASS - 31 passing, 2 accepted known gap(s) (d05, d24), 0 unexpected failure(s), 0 stale" in out
    assert ("GATE (all agents): PASS - 88 passing, 5 accepted known gap(s) (d05, d24, e12, c14, c15), "
            "0 unexpected failure(s), 0 stale known gap(s)") in out


def test_gate_summary_names_an_unexpected_failure(monkeypatch, capsys):
    _with_case(monkeypatch, "discovery", "d01",
               lambda c: c["model_reply"]["json"]["merchant"].update(value="Synthetic receipt"))
    assert offline.main(["--agent", "discovery", "--strict"]) == 1
    out = capsys.readouterr().out
    assert "gate: FAIL - 30 passing, 2 accepted known gap(s) (d05, d24), 1 unexpected failure(s) (d01)" in out


def test_every_case_is_in_exactly_one_gate_bucket(report):
    for part in report["agents"].values():
        buckets = offline.gate_counts(part)
        ids = [i for ids in buckets.values() for i in ids]
        assert sorted(ids) == sorted(r["id"] for r in part["cases"])


def test_backend_view_is_informational_and_separate_from_the_gate(report, monkeypatch):
    part = report["agents"]["discovery"]
    view = part["backend_view"]
    assert "INFORMATIONAL, not gated" in view["note"] and "SIMULATION" in view["note"]
    assert "backend_view" not in part["metrics"]  # the Python score is unchanged by it
    # d10: Python keeps the right 9.99 but no currency ("$"); the backend's pairing rule then drops the amount too.
    assert {"id": "d10", "also_dropped": ["amount"]} in view["cases_losing_a_field"]
    assert view["fields"]["recall"]["numerator"] < part["metrics"]["fields"]["recall"]["numerator"]
    assert view["fields"]["recall"]["denominator"] == part["metrics"]["fields"]["recall"]["denominator"]
    # A worse backend view alone never fails the gate.
    assert offline.problems(report) == []


def test_backend_pairing_simulation():
    assert offline._after_backend_pairing({"merchant": "A", "amount": "1"}) == {"merchant": "A"}
    assert offline._after_backend_pairing({"currency": "MAD"}) == {}
    both = {"amount": "1", "currency": "MAD"}
    assert offline._after_backend_pairing(both) == both


def test_replay_client_refuses_extra_model_turns():
    client = ReplayClient([{"content": "one"}])
    client.chat.completions.create(model="replay", messages=[])
    with pytest.raises(ReplayExhausted):
        client.chat.completions.create(model="replay", messages=[])
