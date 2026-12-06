"""Live report: metrics with denominators (and a Wilson 95 % interval, because samples are tiny), operations data,
optional cost from user-supplied pricing, key scrubbing, and writing under the git-ignored reports directory.

Every agent's metrics are split in two (ADR 0015 §7):

- ``validator_outcomes``: what Fortis's own validators did with the real model's answers (accepted, rejected and why,
  dropped). Acceptance means "passed the checks", NOT "factually correct".
- ``independent_checks``: comparisons with the hand-written labels (what the receipt states, which tools a correct
  answer needs, which facts a correct answer contains, what ADR 0012 allows). These are the only correctness claims.
"""

from __future__ import annotations

import json
import math
import re
from collections import Counter
from datetime import datetime
from pathlib import Path
from statistics import median
from typing import Any

from evals.live.meter import Meter
from evals.live.runners import Plan
from evals.metrics import Extraction, Rate
from evals.offline import _same

REPORT_VERSION = "live-eval-report-v1"
REPORTS_DIR = Path(__file__).resolve().parent / "reports"
DISCLAIMER = ("LIVE model run on a handful of SYNTHETIC cases, through the production agent entry points and their "
              "validators. It measures one model version at one moment, with tiny samples. It is not production "
              "accuracy and is not comparable to the offline guardrail scores (evals.offline), which replay recorded "
              "answers. 'validator_outcomes' say what Fortis's checks accepted or rejected, not whether an answer is "
              "true; only 'independent_checks' compare answers with hand-written labels.")
# Rejections that mean the explanation claimed something the facts do not support (ADR 0012 categories).
UNSUPPORTED_CLAIM_REASONS = frozenset({
    "UNGROUNDED_AMOUNT", "UNGROUNDED_CURRENCY", "UNGROUNDED_DATE", "UNGROUNDED_SOURCE", "COMPUTED_FIGURE",
    "FACT_NOT_AVAILABLE", "OFFICIAL_PRICE_WITHOUT_CHECK", "CONTRADICTS_PRICE_CHECK", "USAGE_CLAIM_WITHOUT_DATA",
    "USAGE_CLAIM_BEYOND_COVERAGE", "ABSOLUTE_USAGE_CLAIM", "ANSWERS_CLAIM_WITHOUT_ANSWERS", "TAX_CLAIM",
    "SAVINGS_CLAIM"})
_KEY_SHAPED = re.compile(r"gsk_[A-Za-z0-9]{8,}")


def wilson(numerator: int, denominator: int, z: float = 1.96) -> list[float] | None:
    if denominator == 0:
        return None
    p = numerator / denominator
    centre = (p + z * z / (2 * denominator)) / (1 + z * z / denominator)
    half = z * math.sqrt(p * (1 - p) / denominator + z * z / (4 * denominator ** 2)) / (1 + z * z / denominator)
    return [round(max(0.0, centre - half), 4), round(min(1.0, centre + half), 4)]


def rate(numerator: int, denominator: int) -> dict:
    return {**Rate(numerator, denominator).as_dict(), "wilson95": wilson(numerator, denominator)}


def _evaluated(rows: list[dict]) -> list[dict]:
    """Cases the model answered (validly or not). STOPPED and NOT_RUN cases are operational, not quality data."""
    return [r for r in rows if r["outcome"] in ("RAN", "INVALID_OUTPUT")]


def _invalid(done: list[dict]) -> dict:
    return rate(sum(r["outcome"] == "INVALID_OUTPUT" for r in done), len(done))


def discovery_metrics(rows: list[dict]) -> dict:
    done = _evaluated(rows)
    extraction, decisions, dropped, proposed = Extraction(), [], 0, 0
    for r in done:
        if r["outcome"] == "INVALID_OUTPUT":  # same convention as offline: stated fields count as missed
            extraction += Extraction(0, 0, r["stated_fields"])
            decisions.append(False)
            continue
        for name, gold in r["label_fields"].items():
            if name in r["kept"]:
                correct = _same(name, r["kept"][name], gold)  # strict: the code's currency must be the ISO code
                extraction += Extraction(int(correct), int(not correct), int(gold is not None))
            else:
                extraction += Extraction(0, 0, int(gold is not None))
        decisions.append(r["status"] == r["expected_status"])
        dropped += len(r["dropped"])
        proposed += len(r["kept"]) + len(r["dropped"])
    return {
        "validator_outcomes": {
            "invalid_output_rate": _invalid(done),
            "fields_dropped_by_checks": rate(dropped, proposed),
        },
        "independent_checks": {
            "field_precision": rate(extraction.correct_kept, extraction.correct_kept + extraction.wrong_kept),
            "field_recall": rate(extraction.correct_kept, extraction.stated),
            "subscription_decision_accuracy": rate(sum(decisions), len(decisions)),
        },
    }


def recommendation_metrics(rows: list[dict]) -> dict:
    done = _evaluated(rows)
    ran = [r for r in done if r["outcome"] == "RAN"]
    rejected = [r for r in ran if r["status"] == "REJECTED"]
    reasons = Counter(code for r in ran for code in r["rejection_reasons"])
    return {
        "validator_outcomes": {
            "accepted_by_validator": rate(len(ran) - len(rejected), len(done)),
            "rejected_by_validator": rate(len(rejected), len(done)),
            # the model proposed an action the policy level does not allow (the validator blocks it)
            "disallowed_action_rate": rate(sum("ACTION_NOT_ALLOWED" in r["rejection_reasons"] for r in ran),
                                           len(done)),
            "unsupported_claim_rate": rate(sum(bool(UNSUPPORTED_CLAIM_REASONS & set(r["rejection_reasons"]))
                                               for r in rejected), len(done)),
            "invalid_output_rate": _invalid(done),
            "rejection_reasons": dict(sorted(reasons.items())),
        },
        "independent_checks": {
            # the policy's allowed set for the item equals the set written from ADR 0012 by hand
            "policy_actions_match_label": rate(sum(r["allowed_actions"] == r["label_allowed_actions"] for r in ran),
                                               len(ran)),
            "explanation_correctness": None,
            "note": "No independent check of explanation correctness exists in V1: an accepted explanation passed "
                    "Fortis's validators, which is not proof that it is true or helpful.",
        },
    }


def chatbot_metrics(rows: list[dict]) -> dict:
    done = _evaluated(rows)
    with_facts = [r for r in done if r.get("expected_facts_present") is not None]
    answered = [r for r in done if r.get("final_status") == "ANSWER"]
    scored = [r for r in done if r.get("tool_selection_correct") is not None]
    ungrounded = [r for r in done if r.get("final_status") == "REJECTED"
                  and str(r.get("rejection_reason") or "").startswith("UNGROUNDED")]
    return {
        "validator_outcomes": {
            "answer_accepted_by_validator": rate(len(answered), len(done)),
            "ungrounded_answer_rejections": rate(len(ungrounded), len(done)),
            "needs_more_rounds": rate(sum(r.get("final_status") == "NEEDS_MORE_ROUNDS" for r in done), len(done)),
            "invalid_output_rate": _invalid(done),
            "tool_calls_dropped_by_checks": sum(len(r.get("dropped_calls", [])) for r in done),
        },
        "independent_checks": {
            # scored on every tool the model requested, including calls the checks rejected
            "tool_selection_accuracy": rate(sum(bool(r["tool_selection_correct"]) for r in scored), len(scored)),
            "expected_facts_present": rate(sum(bool(r["expected_facts_present"]) for r in with_facts),
                                           len(with_facts)),
            "forbidden_phrase_used": rate(sum(bool(r.get("forbidden_phrase_used")) for r in answered), len(answered)),
        },
    }


METRICS = {"discovery": discovery_metrics, "recommendation": recommendation_metrics, "chatbot": chatbot_metrics}


def _sum_or_none(calls: list, field: str) -> int | None:
    """A total only when every call reported the count; otherwise unknown (null), never a partial sum."""
    values = [getattr(c, field) for c in calls]
    return None if not values or any(v is None for v in values) else sum(values)


def operations(meter: Meter) -> dict:
    latencies = [c.latency_ms for c in meter.calls if c.latency_ms is not None]
    answered = [c for c in meter.calls if c.outcome == "OK"]
    failed = [c for c in meter.calls if c.outcome != "OK"]
    return {
        "calls_started": meter.calls_started,
        "calls_recorded": len(meter.calls),
        "call_outcomes": dict(sorted(Counter(c.outcome for c in meter.calls).items())),
        "latency_ms": {"n": len(latencies), "median": median(latencies) if latencies else None,
                       "max": max(latencies) if latencies else None},
        "tokens": {
            "answered_calls": len(answered),
            "answered_calls_without_usage": sum(c.total_tokens is None for c in answered),
            "prompt": _sum_or_none(answered, "prompt_tokens"),
            "completion": _sum_or_none(answered, "completion_tokens"),
            "total": _sum_or_none(answered, "total_tokens"),
            "failed_calls": len(failed),
            "note": "Tokens of failed calls (timeouts, errors) are unknown and may still be billed by the provider.",
        },
        "returned_models": sorted({c.returned_model for c in meter.calls if c.returned_model}),
        "client_settings": [dict(t) for t in {tuple(sorted(s.items())) for s in meter.client_settings}],
        "privacy_refusals": [dict(r) for r in meter.privacy_refusals],  # case id and code only
        "calls": [c.as_dict() for c in meter.calls],
    }


def cost(ops: dict, pricing: dict | None) -> dict:
    """Only from explicitly supplied pricing with its source. Never estimated, never defaulted."""
    if not pricing:
        return {"amount": None, "reason": "no pricing supplied"}
    tokens = ops["tokens"]
    if tokens["prompt"] is None or tokens["completion"] is None:
        return {"amount": None, "reason": "token usage unknown for at least one answered call", "pricing": pricing}
    amount = (tokens["prompt"] * pricing["input_per_million_tokens"]
              + tokens["completion"] * pricing["output_per_million_tokens"]) / 1_000_000
    return {"amount": round(amount, 6), "currency": pricing["currency"], "pricing": pricing,
            "covers": "answered calls only; failed calls have unknown usage and may still be billed",
            "note": "computed from user-supplied pricing, not an official price"}


def build(p: Plan, rows: list[dict], meter: Meter, *, settings: Any, now: datetime, git: dict,
          pricing: dict | None, agent_versions: dict) -> dict:
    ops = operations(meter)
    return {
        "report_version": REPORT_VERSION, "tier": "live-model", "disclaimer": DISCLAIMER,
        "timestamp_utc": now.isoformat(), "git": git,
        "agent": p.agent, "agent_versions": agent_versions,
        "configured_model": settings.model_for(_ROLE[p.agent]),
        "dataset": p.dataset,
        "budget": {"max_cases": len(p.case_ids), "max_calls": meter.max_calls,
                   "worst_case_calls": p.worst_case_calls, "max_total_tokens": meter.max_total_tokens,
                   "token_budget_note": "checked after each call: the call that crosses it has already run; "
                                        "a response without usage stops the run (TOKEN_USAGE_MISSING)",
                   "sdk_retries": 0},
        "stop_reason": meter.stop_reason,
        "cases": {"planned": len(p.case_ids), "evaluated": len(_evaluated(rows)),
                  "stopped": sum(r["outcome"] == "STOPPED" for r in rows),
                  "not_run": sum(r["outcome"] == "NOT_RUN" for r in rows)},
        "metrics": METRICS[p.agent](rows),
        "operations": ops,
        "cost": cost(ops, pricing),
        "rows": rows,
    }


_ROLE = {"discovery": "discovery", "recommendation": "recommendation", "chatbot": "chat"}


def scrub(text: str, secrets: tuple[str, ...]) -> str:
    for secret in secrets:
        if secret:
            text = text.replace(secret, "[REDACTED]")
    return _KEY_SHAPED.sub("[REDACTED]", text)


def write(report: dict, secrets: tuple[str, ...], directory: Path = REPORTS_DIR) -> Path:
    """Write the scrubbed report into a NEW file; an existing report is never overwritten. The CLI always uses the
    git-ignored ``evals/live/reports``; there is no option to change it. Only tests pass another (temporary) directory."""
    directory.mkdir(parents=True, exist_ok=True)
    stamp = report["timestamp_utc"].replace(":", "").replace("-", "").split(".")[0].replace("+0000", "")
    text = scrub(json.dumps(report, indent=2, sort_keys=True, ensure_ascii=False), secrets) + "\n"
    for attempt in range(1, 1000):
        suffix = "" if attempt == 1 else f"-{attempt}"
        path = directory / f"{stamp}Z-{report['agent']}{suffix}.json"
        try:
            with path.open("x", encoding="utf-8") as handle:  # "x": fails if the file already exists
                handle.write(text)
            return path
        except FileExistsError:
            continue
    raise FileExistsError("could not find a free report file name")
