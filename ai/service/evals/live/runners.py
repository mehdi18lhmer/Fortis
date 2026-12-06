"""Live runners: load a live dataset, plan a bounded run, and run each case through the production entry point.

A case result holds structured outcomes only (statuses, kept synthetic field values, actions, reason codes, tool
names, true/false checks). Prompts, raw responses and validated explanation or answer texts are not kept.
"""

from __future__ import annotations

import copy
import hashlib
import json
import re
from dataclasses import dataclass
from decimal import Decimal
from pathlib import Path
from typing import Any

from evals import datasets as offline_datasets
from evals.live.meter import MAX_CASES, MAX_CALLS, Meter, StopRun, metered_groq

LIVE_DATASETS = Path(__file__).resolve().parent / "datasets"
AGENTS = ("discovery", "recommendation", "chatbot")
VERSION = "v1"
# Worst-case model calls per case: Discovery and Recommendation make one; Fori makes a tool step and an answer step.
CALLS_PER_CASE = {"discovery": 1, "recommendation": 1, "chatbot": 2}


class PlanError(ValueError):
    """The requested run is not allowed (unknown cases, too many cases or calls, bad dataset)."""


@dataclass(frozen=True)
class Plan:
    agent: str
    case_ids: tuple[str, ...]
    max_calls: int
    worst_case_calls: int
    dataset: dict[str, Any]  # file, version, sha256 (live file and its offline source)


def live_path(agent: str) -> Path:
    if agent not in AGENTS:
        raise PlanError(f"live V1 supports {', '.join(AGENTS)} only (Research is not in V1)")
    return LIVE_DATASETS / f"{agent}.live.{VERSION}.json"


def load_live(agent: str) -> tuple[dict[str, Any], dict[str, Any], dict[str, Any]]:
    """The live dataset, its offline source (checked by the offline loader), and their identities."""
    raw = live_path(agent).read_bytes()
    live = json.loads(raw.decode("utf-8"))
    validate_live(agent, live)
    source = offline_datasets.load(agent)
    identity = {"file": live_path(agent).name, "version": live["version"], "sha256": hashlib.sha256(raw).hexdigest(),
                "source_file": offline_datasets.path_for(agent).name, "source_sha256": source["_sha256"]}
    return live, source, identity


def validate_live(agent: str, live: Any) -> None:
    if not isinstance(live, dict) or live.get("dataset") != f"{agent}-live" or live.get("version") != VERSION \
            or live.get("synthetic") is not True:
        raise PlanError(f"{agent}: live dataset header must say dataset={agent}-live, version={VERSION}, synthetic=true")
    cases = live.get("cases")
    if not isinstance(cases, list) or not cases:
        raise PlanError(f"{agent}: live dataset has no cases")
    ids = [c.get("id") for c in cases if isinstance(c, dict)]
    if len(ids) != len(cases) or len(set(ids)) != len(ids):
        raise PlanError(f"{agent}: live case ids must be unique")
    problems = offline_datasets.privacy_issues(live)
    if problems:
        raise PlanError(f"{agent}: {problems[0]}")


def plan(agent: str, case_ids: list[str] | None = None, *, max_cases: int = MAX_CASES,
         max_calls: int = MAX_CALLS) -> Plan:
    """Choose the cases and check the budget BEFORE anything runs. Refuses rather than truncating."""
    if not 1 <= max_cases <= MAX_CASES:
        raise PlanError(f"max cases must be 1..{MAX_CASES}")
    if not 1 <= max_calls <= MAX_CALLS:
        raise PlanError(f"max calls must be 1..{MAX_CALLS}")
    live, source, identity = load_live(agent)
    known = [c["id"] for c in live["cases"]]
    if case_ids:
        unknown = [c for c in case_ids if c not in known]
        if unknown:
            raise PlanError(f"unknown {agent} live case(s): {', '.join(unknown)}")
        if len(set(case_ids)) != len(case_ids):
            raise PlanError("a case is listed twice")
        chosen = list(case_ids)
    else:  # default: the first cases that fit both the case and the call limits
        chosen = known[:min(max_cases, max_calls // CALLS_PER_CASE[agent])]
    if not chosen:
        raise PlanError(f"no {agent} case fits {max_calls} call(s): each case may need {CALLS_PER_CASE[agent]}")
    if len(chosen) > max_cases:
        raise PlanError(f"{len(chosen)} cases requested; at most {max_cases} per run")
    worst = len(chosen) * CALLS_PER_CASE[agent]
    if worst > max_calls:
        raise PlanError(f"{len(chosen)} {agent} case(s) may need {worst} model calls; at most {max_calls} per run")
    _resolve_inputs(agent, live, source, chosen)  # every chosen case must resolve before any call
    return Plan(agent, tuple(chosen), max_calls, worst, identity)


def _resolve_inputs(agent: str, live: dict, source: dict, chosen: list[str]) -> list[dict[str, Any]]:
    by_id = {c["id"]: c for c in live["cases"]}
    resolved = []
    if agent == "discovery":
        offline = {c["id"]: c for c in source["cases"]}
        for case_id in chosen:
            if case_id not in offline:
                raise PlanError(f"discovery live case {case_id} is not in {offline_datasets.path_for(agent).name}")
            o = offline[case_id]
            resolved.append({"id": case_id, "receipt": o["receipt"], "label": {
                "is_subscription": o["label"]["is_subscription"], "fields": o["label"]["fields"]},
                "must_not_reach_model": tuple(o.get("must_not_reach_model", []))})
    elif agent == "recommendation":
        from fortis_ai.api import recommendation_wire

        items = {k: source["items"][k] for k in live["reuse_items"]} | live["extra_items"]
        for case_id in chosen:
            case = by_id[case_id]
            if case["item"] not in items:
                raise PlanError(f"recommendation live case {case_id}: unknown item {case['item']}")
            request = recommendation_wire.RecommendationGenerateRequest.model_validate({
                "schema_version": "ai-api-v1", "request_id": f"live-eval-{case_id}", "as_of": live["as_of"],
                "includes_all_subscriptions": False, "items": [copy.deepcopy(items[case["item"]])]})
            resolved.append({"id": case_id, "request": request, "label": case["label"],
                             "level": items[case["item"]]["assessment"]["level"]})
    else:
        results = source["tool_results"]
        for case_id in chosen:
            case = by_id[case_id]
            missing = [k for k in live["tool_fixtures"].values() if k not in results]
            if missing:
                raise PlanError(f"chatbot tool fixture(s) not in the offline dataset: {missing}")
            resolved.append({"id": case_id, "question": case["question"], "allowed_tools": case["allowed_tools"],
                             "label": case["label"],
                             "fixtures": {tool: results[key] for tool, key in live["tool_fixtures"].items()}})
    return resolved


def resolved_cases(p: Plan) -> list[dict[str, Any]]:
    live, source, _ = load_live(p.agent)
    return _resolve_inputs(p.agent, live, source, list(p.case_ids))


# ---- running ---------------------------------------------------------------------------------------------

def run_cases(p: Plan, settings: Any, meter: Meter) -> list[dict[str, Any]]:
    """One case at a time. After an API failure or a spent budget the remaining cases are NOT_RUN."""
    runner = {"discovery": _discovery_case, "recommendation": _recommendation_case, "chatbot": _chat_case}[p.agent]
    rows = []
    for case in resolved_cases(p):
        if meter.stop_reason:
            rows.append({"id": case["id"], "outcome": "NOT_RUN"})
            continue
        meter.sensitive_values = case.get("must_not_reach_model", ())
        calls_before, refusals_before = meter.calls_started, len(meter.privacy_refusals)
        try:
            with metered_groq(meter, case["id"]):
                row = runner(case, settings, meter)
        except KeyboardInterrupt:  # Ctrl-C: stop, keep what was measured, write the partial report
            meter.stop_reason = "INTERRUPTED"
            row = {"id": case["id"], "outcome": "STOPPED"}
        except Exception as error:  # a bug or an unexpected failure: stop, keep only the error class
            meter.stop("UNEXPECTED_ERROR")
            row = {"id": case["id"], "outcome": "STOPPED", "error_class": type(error).__name__}
        if row["outcome"] in ("RAN", "INVALID_OUTPUT") and meter.calls_started == calls_before:
            # the model answered but the meter saw no call: something reached the model around it
            meter.stop("UNMETERED_CALL")
            row = {"id": case["id"], "outcome": "STOPPED"}
        if row["outcome"] == "CALL_FAILED" and not meter.stop_reason:
            meter.stop("AGENT_CALL_FAILED")  # the agent failed without an API error: stop, never drop the case
        if "must_not_reach_model" in case:
            row["privacy_refusals"] = len(meter.privacy_refusals) - refusals_before
        if meter.stop_reason and row["outcome"] in ("CALL_FAILED", "STOPPED"):
            row["outcome"] = "STOPPED"
            row["stop_reason"] = meter.stop_reason
        rows.append(row)
    return rows


def _discovery_case(case: dict, settings: Any, meter: Meter) -> dict:
    from fortis_ai.agents import discovery

    label = case["label"]
    expected = "COMPLETED" if label["is_subscription"] else "ABSTAINED"
    try:
        result = discovery.discover(case["receipt"], settings)
    except discovery.DiscoveryUnavailable as error:
        outcome = "STOPPED" if meter.stop_reason else ("INVALID_OUTPUT" if error.code == "LLM_INVALID_OUTPUT"
                                                       else "CALL_FAILED")
        return {"id": case["id"], "outcome": outcome, "expected_status": expected, "status": None,
                "kept": {}, "dropped": [], "stated_fields": _stated(label)}
    kept = {name: f.value for name, f in result.fields.items() if f is not None}
    return {"id": case["id"], "outcome": "RAN", "expected_status": expected, "status": result.status,
            "kept": kept, "dropped": list(result.dropped), "stated_fields": _stated(label),
            "label_fields": label["fields"]}


def _stated(label: dict) -> int:
    return sum(v is not None for v in label["fields"].values())


def _recommendation_case(case: dict, settings: Any, meter: Meter) -> dict:
    from fortis_ai.agents import recommendation
    from fortis_ai.api import recommendation_wire

    request = case["request"]
    try:
        result = recommendation.recommend(recommendation_wire.to_items(request), request.as_of, settings,
                                          includes_all_subscriptions=request.includes_all_subscriptions)
    except recommendation.RecommendationUnavailable as error:
        outcome = "STOPPED" if meter.stop_reason else ("INVALID_OUTPUT" if error.code == "LLM_INVALID_OUTPUT"
                                                       else "CALL_FAILED")
        return {"id": case["id"], "outcome": outcome, "level": case["level"]}
    item = result.items[0]
    return {"id": case["id"], "outcome": "RAN", "level": case["level"], "status": item.status,
            "action": item.action, "rejection_reasons": sorted(item.rejection_reasons),
            "facts_used": sorted(item.facts_used),
            # the policy's allowed set for this item, compared with the independently written ADR 0012 label
            "allowed_actions": sorted(item.allowed_actions), "label_allowed_actions": sorted(case["label"]["allowed_actions"])}


def _chat_case(case: dict, settings: Any, meter: Meter) -> dict:
    from fortis_ai.agents import chatbot

    label = case["label"]
    conversation = [{"role": "user", "content": case["question"]}]
    # tools_requested: every tool the model asked for at the tool step, INCLUDING calls the checks rejected; tool
    # selection is scored on it. tools_chosen: the calls that survived the checks and were answered.
    row: dict[str, Any] = {"id": case["id"], "outcome": "RAN", "tools_requested": [], "tools_chosen": [],
                           "dropped_calls": [], "final_status": None, "rejection_reason": None, "steps": 0}
    try:
        step = chatbot.chat_step(conversation, (), case["allowed_tools"], settings)
        row["steps"] = 1
        row["dropped_calls"] = list(step.dropped_calls)
        row["tools_requested"] = sorted({c.name for c in step.tool_calls} | set(step.dropped_calls))
        if step.status == "TOOL_CALLS":
            row["tools_chosen"] = sorted({c.name for c in step.tool_calls})
            results = tuple(chatbot.ToolResult(c.id, c.name, case["fixtures"].get(c.name, {"error": "UNAVAILABLE"}))
                            for c in step.tool_calls)
            step = chatbot.chat_step(conversation, (chatbot.ToolRound(step.tool_calls, results),),
                                     case["allowed_tools"], settings)
            row["steps"] = 2
            row["dropped_calls"] += list(step.dropped_calls)
    except chatbot.ChatUnavailable as error:
        row["outcome"] = "STOPPED" if meter.stop_reason else ("INVALID_OUTPUT" if error.code == "LLM_INVALID_OUTPUT"
                                                              else "CALL_FAILED")
        row.update(_tool_checks(row["tools_requested"], label) if row["steps"] else {"tool_selection_correct": None})
        return row
    row["final_status"] = "NEEDS_MORE_ROUNDS" if step.status == "TOOL_CALLS" else step.status
    row["rejection_reason"] = step.rejection_reason
    row.update(_tool_checks(row["tools_requested"], label))
    answer = step.answer if step.status == "ANSWER" else None
    row["expected_facts_present"] = None if answer is None or not label["expected_facts"] else \
        all(has_fact(answer, fact) for fact in label["expected_facts"])
    row["forbidden_phrase_used"] = None if answer is None else \
        any(phrase.casefold() in answer.casefold() for phrase in label["forbidden_phrases"])
    return row


def _tool_checks(requested: list[str], label: dict) -> dict:
    """Every requested tool must be acceptable (a rejected, unoffered or invented tool fails the case), and at least
    one required tool must be among them when the question needs one."""
    required = label["required_one_of"]
    ok = set(requested) <= set(label["acceptable_tools"]) and (not required or bool(set(requested) & set(required)))
    return {"tool_selection_correct": ok}


_NUMBER = re.compile(r"\d+(?:[.,  ]\d+)*")
_PLAIN_NUMBER = re.compile(r"\d+(?:\.\d+)?")


def has_fact(text: str, fact: str) -> bool:
    """A numeric fact ("80", "158.99") is present when a number in the text has exactly that VALUE in one of its
    readings ("80.00", "158,99", "1,299.00" or "1 299,00", read by the chatbot's own amount helper). A plain space
    never joins two numbers. Any other fact (a date, a name) must appear as a whole word."""
    if _PLAIN_NUMBER.fullmatch(fact):
        from fortis_ai.agents.chatbot import _readings

        wanted = Decimal(fact)
        return any(wanted in _readings(token) for token in _NUMBER.findall(text))
    return re.search(rf"(?<![\w.]){re.escape(fact)}(?![\w]|\.\d)", text) is not None


__all__ = ["AGENTS", "CALLS_PER_CASE", "Plan", "PlanError", "plan", "run_cases", "StopRun"]
