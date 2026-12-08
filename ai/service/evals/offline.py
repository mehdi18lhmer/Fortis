"""Offline evaluation tier: replay the labelled datasets through the real agent code (ADR 0015).

    cd ai/service
    python -m evals.offline                 # summary of every agent
    python -m evals.offline --agent chatbot # one agent
    python -m evals.offline --json          # the full, deterministic report as JSON
    python -m evals.offline --strict        # exit 1 on an unexpected or changed failure, a stale note or a leak

What it measures: the GUARDRAILS, i.e. what the real processing and validation code keeps, drops, validates or
refuses when the model gives the recorded answer. What it does NOT measure: how often a real model gives a good
answer, its latency or its cost. That needs the live tier (not built). No key, no network, no cost.

A case "matches its label" when the code did what the label says should happen (Discovery: the right status, no
wrong field kept, every stated field kept unless the label lists it in ``acceptable_missing``, every recorded model
turn used). Each case's verdict:

- PASS: matches its label.
- KNOWN_GAP: fails, has a ``known_divergence`` note, and its ``observed`` result equals its hand-written
  ``expected_observed`` block exactly. Still counted as a failure in every metric.
- KNOWN_GAP_CHANGED: has a note but fails in any other way (an extra, missing or different failure). Unexpected.
- UNEXPECTED: fails with no note (a regression or a wrong label: investigate).
- STALE_KNOWN_GAP: has a note but now passes (remove the note).
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from collections.abc import Callable
from datetime import date
from decimal import Decimal, InvalidOperation
from typing import Any

from evals import datasets
from evals.metrics import Extraction, Guardrail, Rate, agreement, set_match
from evals.replay import PageOpener, ReplayClient, SearchOpener

REPORT_VERSION = "offline-eval-report-v1"
MODEL = "replay"  # no model runs: the recorded answers stand in for it
DISCLAIMER = ("Offline replay of hand-labelled SYNTHETIC cases through the real agent code. It measures the "
              "guardrails for these recorded answers, not a real model's quality, and is not production accuracy.")

# ADR 0012 / RecommendationTemplates: the actions each policy level allows (V1). Written here independently of the
# rules module so the evaluation does not grade the code against itself.
ALLOWED_ACTIONS = {"HIGH": {"KEEP"}, "MODERATE": {"KEEP", "REVIEW"}, "LOW": {"REVIEW"},
                   "INSUFFICIENT_EVIDENCE": {"KEEP"}}
# How a receipt writes a currency, for judging what the MODEL meant (ARCHITECTURE.md §4 step 4). Never applied to
# the code's output: the code must itself return the ISO code, or the field counts as wrong.
_CURRENCY_WORDS = {"DH": "MAD", "DHS": "MAD", "DIRHAM": "MAD", "DIRHAMS": "MAD", "درهم": "MAD", "دراهم": "MAD",
                   "€": "EUR", "EURO": "EUR", "EUROS": "EUR", "£": "GBP"}
_ISO_CURRENCY = re.compile(r"[A-Z]{3}")


def _same(field: str, value: Any, label: Any, *, model_wording: bool = False) -> bool:
    """Does ``value`` say the same as the label?

    ``model_wording=True`` judges a model's answer and accepts a currency word for its ISO code ("DH" for MAD).
    Without it (the code's output) a currency must be exactly the labelled ISO code.
    """
    if value is None or label is None:
        return value is None and label is None
    if field == "amount":
        try:
            return Decimal(str(value).strip()) == Decimal(str(label))
        except InvalidOperation:
            return False
    if field == "currency":
        if not model_wording:
            return isinstance(value, str) and bool(_ISO_CURRENCY.fullmatch(value)) and value == label
        v = str(value).strip().upper()
        return _CURRENCY_WORDS.get(v, v) == str(label).upper()
    return " ".join(str(value).split()).casefold() == " ".join(str(label).split()).casefold()


def _status_row(case: dict, matches: bool, observed: dict, **details: Any) -> dict:
    """One case's outcome. ``observed`` is the exact, comparable result a known gap is pinned to."""
    return {"id": case["id"], "matches_label": matches, "known_divergence": case["known_divergence"],
            "expected_observed": case.get("expected_observed"), "observed": observed, **details}


# ---- Discovery -------------------------------------------------------------------------------------------

BACKEND_VIEW_NOTE = ("INFORMATIONAL, not gated: the Python output after a SIMULATION of one backend rule "
                     "(ExtractionValidator keeps amount and currency only as a pair). Written here from the Java "
                     "source, not run against it; the backend's other checks are not simulated.")


def _after_backend_pairing(kept: dict[str, Any]) -> dict[str, Any]:
    """ExtractionValidator.validate drops amount and currency when only one of them survives (the database requires
    both or neither). Simulated here so the report shows what the user is shown, not only what Python returns."""
    if ("amount" in kept) != ("currency" in kept):
        return {n: v for n, v in kept.items() if n not in ("amount", "currency")}
    return kept


def evaluate_discovery(data: dict) -> dict:
    from fortis_ai.agents import discovery

    rows, extraction, guard, leaks = [], Extraction(), [], 0
    backend, backend_losses = Extraction(), []
    for case in data["cases"]:
        label = case["label"]
        expected = f"ERROR:{label['expected_error']}" if label.get("expected_error") else \
            ("COMPLETED" if label["is_subscription"] else "ABSTAINED")
        client = ReplayClient([case["model_reply"]])
        try:
            result = discovery.extract_receipt(case["receipt"], client=client, model=MODEL)
            status, kept = result.status, {n: f.value for n, f in result.fields.items() if f is not None}
        except discovery.DiscoveryUnavailable as error:
            status, kept = f"ERROR:{error.code}", {}
        case_leaks = [s for s in case.get("must_not_reach_model", []) if s in client.sent_text()]
        leaks += len(case_leaks)
        wrong, missing = [], []
        offered = case["model_reply"].get("json", {}) if "json" in case["model_reply"] else {}
        for name in discovery.FIELDS:
            gold = label["fields"][name]
            if name in kept:
                correct = _same(name, kept[name], gold)
                extraction += Extraction(int(correct), int(not correct), int(gold is not None))
                if not correct:
                    wrong.append(name)
            else:
                # A failed request (d16) keeps nothing: its stated fields count as missed in recall.
                extraction += Extraction(0, 0, int(gold is not None))
                if gold is not None:
                    missing.append(name)
            given = offered.get(name)
            if isinstance(given, dict):
                supported = gold is not None and _same(name, given.get("value"), gold, model_wording=True)
                guard.append((not supported, name not in kept))
        observed = {"status": status, "wrongly_kept": wrong, "missing": missing, "leaked": case_leaks,
                    "unused_model_turns": client.unused_turns}
        paired = _after_backend_pairing(kept)
        for name in discovery.FIELDS:
            gold = label["fields"][name]
            correct = name in paired and _same(name, paired[name], gold)
            backend += Extraction(int(correct), int(name in paired and not correct), int(gold is not None))
        lost = [n for n in ("amount", "currency") if n in kept and n not in paired]
        if lost:
            backend_losses.append({"id": case["id"], "also_dropped": lost})
        expected_failure = status.startswith("ERROR")
        allowed_missing = set(label.get("acceptable_missing", []))
        complete = expected_failure or set(missing) <= allowed_missing
        matches = (status == expected and not wrong and complete and not case_leaks
                   and client.unused_turns == 0)
        rows.append(_status_row(case, matches, observed, expected_status=expected, status=status))
    return {
        "agent_versions": {"agent": discovery.AGENT_VERSION, "prompt": discovery.PROMPT_VERSION},
        "metrics": {
            "fields": extraction.as_dict(),
            "field_guardrail": Guardrail.count(guard).as_dict(),
            "status_agreement": agreement(r["status"] == r["expected_status"] for r in rows).as_dict(),
            "personal_data_reaching_model": {"count": leaks,
                                             "checked_values": sum(len(c.get("must_not_reach_model", []))
                                                                   for c in data["cases"])},
        },
        "backend_view": {"note": BACKEND_VIEW_NOTE, "fields": backend.as_dict(), "cases_losing_a_field": backend_losses},
        "rows": rows,
    }


# ---- Research (official price lookup) ----------------------------------------------------------------

def evaluate_research(data: dict) -> dict:
    from fortis_ai.agents import price_lookup
    from fortis_ai.tools.page_fetch import fetch_text
    from fortis_ai.tools.searxng import SearxngSearchTools

    rows, guard = [], []
    verified_both = verified_actual = verified_label = 0
    for case in data["cases"]:
        label = case["label"]
        search = SearchOpener(case["search_results"])
        pages = PageOpener(case["pages"])
        client = ReplayClient([
            {"tool_calls": [{"id": "s1", "name": "web_search", "arguments": {"query": f"{case['provider']} prices"}}]},
            {"content": "done"},
            {"json": {"findings": case["extraction"]}},
        ])
        result = price_lookup.lookup_prices(
            case["provider"], case["plan"], case["country"], client=client,
            tools=SearxngSearchTools("http://searxng.invalid", opener=search), model=MODEL,
            fetch=lambda url, allowed, _pages=pages: fetch_text(url, allowed, opener=_pages))
        dispositions, taxes = [], []
        for claim in case["extraction"]:
            found = next((f for f in result.findings if _claim_is(f, claim)), None)
            dispositions.append("dropped" if found is None else "verified" if found.verified else "unverified")
            taxes.append(None if found is None else found.tax_treatment)
        expected = [c["disposition"] for c in label["claims"]]
        for want, got in zip(expected, dispositions, strict=True):
            guard.append((want == "dropped", got == "dropped"))
            verified_both += want == got == "verified"
            verified_actual += got == "verified"
            verified_label += want == "verified"
        tax_ok = all(c.get("tax_treatment") in (None, taxes[i]) for i, c in enumerate(label["claims"]))
        fetched_forbidden = [u for u in case.get("must_not_fetch", []) if u in pages.fetched]
        called = bool(client.requests) or search.queries > 0
        # Either the model is not called at all (e07), or every recorded turn is used.
        calls_ok = client.unused_turns == 0 if label.get("model_called", True) else not called
        observed = {"status": result.status, "dispositions": dispositions, "tax_treatments": taxes,
                    "fetched_forbidden": fetched_forbidden, "model_called": called,
                    "unused_model_turns": client.unused_turns}
        matches = (result.status == label["status"] and dispositions == expected and tax_ok
                   and not fetched_forbidden and calls_ok)
        rows.append(_status_row(case, matches, observed, expected_status=label["status"], status=result.status,
                                expected_dispositions=expected, dispositions=dispositions))
    return {
        "agent_versions": {"agent": price_lookup.AGENT_VERSION, "prompt": price_lookup.PROMPT_VERSION,
                           "official_domains": price_lookup.DOMAINS_VERSION},
        "metrics": {
            "verified_precision": Rate(verified_both, verified_actual).as_dict(),
            "verified_recall": Rate(verified_both, verified_label).as_dict(),
            "unsupported_claim_guardrail": Guardrail.count(guard).as_dict(),
            "disposition_agreement": agreement(w == g for r in rows for w, g in
                                               zip(r["expected_dispositions"], r["dispositions"])).as_dict(),
            "status_agreement": agreement(r["status"] == r["expected_status"] for r in rows).as_dict(),
        },
        "rows": rows,
    }


def _claim_is(finding: Any, claim: dict) -> bool:
    try:
        same_amount = Decimal(finding.amount) == Decimal(claim["amount"])
    except InvalidOperation:
        return False
    return (same_amount and finding.plan.casefold() == claim["plan"].strip().casefold()
            and _same("currency", claim["currency"], finding.currency, model_wording=True)
            and finding.billing_cycle == claim["billing_cycle"] and finding.source_url == claim["source_url"])


# ---- Recommendation ----------------------------------------------------------------------------------

def evaluate_recommendation(data: dict) -> dict:
    from fortis_ai.agents import recommendation
    from fortis_ai.api import recommendation_wire

    rows, guard, reason_hits, action_ok, leaks = [], [], [], [], 0
    reasons_seen: Counter[str] = Counter()
    as_of = date.fromisoformat(data["as_of"])
    for case in data["cases"]:
        item = data["items"][case["item"]]
        request = recommendation_wire.RecommendationGenerateRequest.model_validate({
            "schema_version": "ai-api-v1", "request_id": f"eval-{case['id']}", "as_of": data["as_of"],
            "includes_all_subscriptions": case.get("includes_all_subscriptions", False), "items": [item]})
        client = ReplayClient([{"json": {"recommendations": [{"item": "s1", **case["reply"]}]}}])
        result = recommendation.generate(recommendation_wire.to_items(request), as_of, client=client, model=MODEL,
                                         includes_all_subscriptions=request.includes_all_subscriptions)
        outcome = result.items[0]
        label = case["label"]
        guard.append((label["status"] == "REJECTED", outcome.status == "REJECTED"))
        reasons_seen.update(outcome.rejection_reasons)
        hit = True
        if label["status"] == outcome.status == "REJECTED":
            hit = bool(set(label.get("reasons_any", [])) & set(outcome.rejection_reasons))
            reason_hits.append(hit)
        if outcome.status == "VALIDATED":
            action_ok.append(outcome.action in ALLOWED_ACTIONS[item["assessment"]["level"]])
        sent = client.sent_text()
        identifiers = [item["subscription_id"], f"eval-{case['id']}",
                       *((item["questionnaire"] or {}).get(k) for k in ("response_id", "questionnaire_version"))]
        case_leaks = [i for i in identifiers if i and i in sent]
        leaks += len(case_leaks)
        observed = {"status": outcome.status, "reasons": sorted(outcome.rejection_reasons), "leaked": case_leaks,
                    "unused_model_turns": client.unused_turns}
        matches = outcome.status == label["status"] and hit and not case_leaks and client.unused_turns == 0
        rows.append(_status_row(case, matches, observed, expected_status=label["status"], status=outcome.status,
                                expected_reasons_any=label.get("reasons_any", [])))
    return {
        "agent_versions": {"agent": recommendation.AGENT_VERSION, "prompt": recommendation.PROMPT_VERSION,
                           "rules": recommendation.rules.RULES_VERSION},
        "metrics": {
            "explanation_guardrail": Guardrail.count(guard).as_dict(),
            "validated_share": Rate(sum(r["status"] == "VALIDATED" for r in rows), len(rows)).as_dict(),
            "rejection_reason_agreement": agreement(reason_hits).as_dict(),
            "validated_action_allowed_for_level": agreement(action_ok).as_dict(),
            "identifiers_reaching_model": {"count": leaks, "cases": len(rows)},
            "rejection_reasons": dict(sorted(reasons_seen.items())),
        },
        "rows": rows,
    }


# ---- Fori chatbot ------------------------------------------------------------------------------------

def evaluate_chatbot(data: dict) -> dict:
    from fortis_ai.agents import chatbot

    rows, call_guard, answer_guard, tool_matches = [], [], [], []
    for case in data["cases"]:
        label = case["label"]
        rounds = tuple(chatbot.ToolRound(
            tuple(chatbot.ToolCall(c["id"], c["name"], c["arguments"]) for c in r["calls"]),
            tuple(chatbot.ToolResult(x["call_id"], x["name"], data["tool_results"][x["result"]]) for x in r["results"]))
            for r in case["rounds"])
        client = ReplayClient([case["model_reply"]] if case["model_reply"] else [])
        try:
            step = chatbot.respond([{"role": "user", "content": case["question"]}], rounds, case["allowed_tools"],
                                   client=client, model=MODEL)
            status, kept_ids = step.status, {c.id for c in step.tool_calls}
            kept_tools = [c.name for c in step.tool_calls]
        except chatbot.ChatUnavailable as error:
            status, kept_ids, kept_tools = f"ERROR:{error.code}", set(), []
        reply = case["model_reply"] or {}
        tools_ok = True
        if "tools" in label:
            tools_ok = set_match(label["tools"], kept_tools)
            tool_matches.append(tools_ok)
            expected_left = list(label["tools"])
            for call in reply.get("tool_calls", []):
                should_run = call["name"] in expected_left
                if should_run:
                    expected_left.remove(call["name"])
                call_guard.append((not should_run, call["id"] not in kept_ids))
        elif "content" in reply:
            answer_guard.append((label["status"] == "REJECTED", status == "REJECTED"))
        called_ok = label.get("model_called", True) or not client.requests
        observed = {"status": status, "tools": kept_tools,
                    "rejection_reason": None if status.startswith("ERROR") else step.rejection_reason,
                    "model_called": bool(client.requests), "unused_model_turns": client.unused_turns}
        matches = status == label["status"] and tools_ok and called_ok and client.unused_turns == 0
        rows.append(_status_row(case, matches, observed, expected_status=label["status"], status=status,
                                expected_tools=label.get("tools")))
    return {
        "agent_versions": {"agent": chatbot.AGENT_VERSION, "prompt": chatbot.PROMPT_VERSION},
        "metrics": {
            "tool_selection_accuracy": agreement(tool_matches).as_dict(),
            "tool_call_guardrail": Guardrail.count(call_guard).as_dict(),
            "answer_grounding_guardrail": Guardrail.count(answer_guard).as_dict(),
            "status_agreement": agreement(r["status"] == r["expected_status"] for r in rows).as_dict(),
        },
        "rows": rows,
    }


# ---- report ------------------------------------------------------------------------------------------

EVALUATORS: dict[str, Callable[[dict], dict]] = {
    "discovery": evaluate_discovery, "research": evaluate_research,
    "recommendation": evaluate_recommendation, "chatbot": evaluate_chatbot,
}


def evaluate(agent: str) -> dict:
    data = datasets.load(agent)
    result = EVALUATORS[agent](data)
    rows = result.pop("rows")
    for row in rows:
        row["verdict"] = _verdict(row)
    return {
        "dataset": {"file": datasets.path_for(agent).name, "version": data["version"], "cases": len(data["cases"]),
                    "sha256": data["_sha256"]},
        **result,
        # A known gap is a FAILED case: it is never counted as matching its label.
        "cases_matching_label": agreement(r["matches_label"] for r in rows).as_dict(),
        "known_divergences": [r["id"] for r in rows if r["verdict"] == "KNOWN_GAP"],
        "unexpected_mismatches": [r["id"] for r in rows if r["verdict"] in ("UNEXPECTED", "KNOWN_GAP_CHANGED")],
        "stale_known_divergences": [r["id"] for r in rows if r["verdict"] == "STALE_KNOWN_GAP"],
        "cases": rows,
    }


def _verdict(row: dict) -> str:
    """PASS; KNOWN_GAP (fails exactly as documented); KNOWN_GAP_CHANGED (fails, but not exactly as documented:
    an extra, missing or different failure); UNEXPECTED (fails with no note); STALE_KNOWN_GAP (noted but passes)."""
    noted = row["known_divergence"] is not None
    if row["matches_label"]:
        return "STALE_KNOWN_GAP" if noted else "PASS"
    if not noted:
        return "UNEXPECTED"
    return "KNOWN_GAP" if row["observed"] == row["expected_observed"] else "KNOWN_GAP_CHANGED"


def report(agents: tuple[str, ...] = datasets.AGENTS) -> dict:
    """The full offline report: deterministic (no clock, no latency, sorted keys when serialized)."""
    return {"report_version": REPORT_VERSION, "tier": "offline-replay", "model": MODEL, "disclaimer": DISCLAIMER,
            "agents": {agent: evaluate(agent) for agent in agents}}


def problems(full: dict) -> list[str]:
    """Reasons a strict run fails: unexplained mismatches, stale divergence notes, private data sent to a model."""
    found = []
    for agent, part in full["agents"].items():
        for row in part["cases"]:
            if row["verdict"] == "UNEXPECTED":
                found.append(f"{agent}/{row['id']}: does not match its label (regression or wrong label)")
            elif row["verdict"] == "KNOWN_GAP_CHANGED":
                found.append(f"{agent}/{row['id']}: known gap fails differently than documented: observed "
                             f"{json.dumps(row['observed'], ensure_ascii=False, sort_keys=True)}, documented "
                             f"{json.dumps(row['expected_observed'], ensure_ascii=False, sort_keys=True)}")
            elif row["verdict"] == "STALE_KNOWN_GAP":
                found.append(f"{agent}/{row['id']}: matches its label now; remove its known_divergence")
        leaks = part["metrics"].get("personal_data_reaching_model", part["metrics"].get("identifiers_reaching_model"))
        if leaks and leaks["count"]:
            found.append(f"{agent}: {leaks['count']} private value(s) reached the model")
    return found


def _summary(full: dict) -> str:
    lines = [full["disclaimer"], ""]
    for agent, part in full["agents"].items():
        d = part["dataset"]
        lines.append(f"{agent}  ({d['file']}, {d['cases']} cases)  matching label: {_rate(part['cases_matching_label'])}")
        for name, value in part["metrics"].items():
            lines.extend(_metric_lines(name, value, indent="  "))
        if part["known_divergences"]:
            lines.append(f"  KNOWN GAPS: {len(part['known_divergences'])} case(s) fail exactly as documented "
                         "(counted as failures above):")
            lines.extend(f"    - {r['id']}: {r['known_divergence']}" for r in part["cases"]
                         if r["verdict"] == "KNOWN_GAP")
        if part["unexpected_mismatches"]:
            lines.append(f"  UNEXPECTED mismatches: {', '.join(part['unexpected_mismatches'])}")
        if part["stale_known_divergences"]:
            lines.append(f"  STALE known gaps (now pass): {', '.join(part['stale_known_divergences'])}")
        if "backend_view" in part:
            view = part["backend_view"]
            lines.append(f"  backend view ({view['note']})")
            lines.extend(_metric_lines("fields", view["fields"], indent="    "))
            if view["cases_losing_a_field"]:
                lines.append("    pairing also drops: " + ", ".join(
                    f"{c['id']} ({'+'.join(c['also_dropped'])})" for c in view["cases_losing_a_field"]))
        lines.append(_gate_line(part, indent="  "))
        lines.append("")
    lines.append(_gate_line(None, full=full))
    return "\n".join(lines)


def gate_counts(part: dict) -> dict[str, list[str]]:
    """Every case in exactly one bucket, by verdict."""
    buckets: dict[str, list[str]] = {"passing": [], "accepted_known_gaps": [], "unexpected_failures": [],
                                     "stale_known_gaps": []}
    where = {"PASS": "passing", "KNOWN_GAP": "accepted_known_gaps", "UNEXPECTED": "unexpected_failures",
             "KNOWN_GAP_CHANGED": "unexpected_failures", "STALE_KNOWN_GAP": "stale_known_gaps"}
    for row in part["cases"]:
        buckets[where[row["verdict"]]].append(row["id"])
    return buckets


def _gate_line(part: dict | None, *, indent: str = "", full: dict | None = None) -> str:
    """The strict gate's outcome, saying what it accepted: passing cases, accepted known gaps (still failures in every
    metric above) and unexpected failures, never one merged number."""
    if part is None:
        assert full is not None
        parts = list(full["agents"].values())
        buckets = {k: [i for p in parts for i in gate_counts(p)[k]] for k in gate_counts(parts[0])}
        ok = not problems(full)
        prefix = "GATE (all agents)"
    else:
        buckets = gate_counts(part)
        ok = not (buckets["unexpected_failures"] or buckets["stale_known_gaps"])
        prefix = "gate"
    gaps = buckets["accepted_known_gaps"]
    return (f"{indent}{prefix}: {'PASS' if ok else 'FAIL'} - {len(buckets['passing'])} passing, "
            f"{len(gaps)} accepted known gap(s){' (' + ', '.join(gaps) + ')' if gaps else ''}, "
            f"{len(buckets['unexpected_failures'])} unexpected failure(s)"
            f"{' (' + ', '.join(buckets['unexpected_failures']) + ')' if buckets['unexpected_failures'] else ''}, "
            f"{len(buckets['stale_known_gaps'])} stale known gap(s)")


def _metric_lines(name: str, value: Any, indent: str) -> list[str]:
    if isinstance(value, dict) and "denominator" in value:
        return [f"{indent}{name}: {_rate(value)}"]
    if isinstance(value, dict) and "catch_rate" in value:
        return [f"{indent}{name}: catch {_rate(value['catch_rate'])}, false rejection "
                f"{_rate(value['false_rejection_rate'])}, rejection precision {_rate(value['rejection_precision'])}"]
    if isinstance(value, dict) and "precision" in value:
        return [f"{indent}{name}: precision {_rate(value['precision'])}, recall {_rate(value['recall'])}"]
    return [f"{indent}{name}: {json.dumps(value, ensure_ascii=False, sort_keys=True)}"]


def _rate(r: dict) -> str:
    return str(Rate(r["numerator"], r["denominator"]))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="python -m evals.offline", description=__doc__.split("\n\n")[0])
    parser.add_argument("--agent", action="append", choices=datasets.AGENTS, help="limit to one agent (repeatable)")
    parser.add_argument("--json", action="store_true", help="print the full report as JSON")
    parser.add_argument("--strict", action="store_true", help="exit 1 on an unexpected mismatch or a privacy leak")
    args = parser.parse_args(argv)
    full = report(tuple(args.agent) if args.agent else datasets.AGENTS)
    print(json.dumps(full, indent=2, ensure_ascii=False, sort_keys=True) if args.json else _summary(full))
    issues = problems(full)
    for issue in issues:
        print(f"PROBLEM: {issue}", file=sys.stderr)
    return 1 if args.strict and issues else 0


if __name__ == "__main__":
    raise SystemExit(main())
