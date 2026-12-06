"""Live evaluation CLI (ADR 0015, live tier V1). Dry run unless explicitly executed.

    cd ai/service
    python -m evals.live.run --agent discovery --cases d01,d02,d12          # dry run: plan only, no client, no key
    FORTIS_EVAL_LIVE=1 GROQ_API_KEY=... python -m evals.live.run --agent discovery --cases d01,d02,d12 --execute

A real run needs ALL of: ``--execute``, ``FORTIS_EVAL_LIVE=1`` and ``GROQ_API_KEY`` in the process environment (the
repository ``.env`` file is never read here). At most 10 cases and 10 model calls per run, one case at a time, no SDK
retries; the run stops at the first API failure or spent budget. Reports go to ``evals/live/reports/`` (git-ignored).

Exit codes: 0 done (or dry run), 2 refused (plan or gate), 3 the run stopped early (see ``stop_reason``).
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
from datetime import UTC, datetime
from pathlib import Path
from typing import Any, TextIO

from evals.live import report as live_report
from evals.live.meter import DEFAULT_MAX_TOTAL_TOKENS, MAX_CALLS, MAX_CASES, Meter
from evals.live.runners import AGENTS, CALLS_PER_CASE, PlanError, plan, run_cases

LIVE_FLAG = "FORTIS_EVAL_LIVE"
REPO_ROOT = Path(__file__).resolve().parents[4]


def _parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="python -m evals.live.run", description="Live model evaluation (dry run by default).")
    p.add_argument("--agent", required=True, choices=AGENTS, help="Research is not in live V1")
    p.add_argument("--cases", help="comma-separated live case ids (default: the first cases up to the limits)")
    p.add_argument("--max-cases", type=int, default=MAX_CASES, help=f"1..{MAX_CASES}")
    p.add_argument("--max-calls", type=int, default=MAX_CALLS, help=f"1..{MAX_CALLS}")
    p.add_argument("--max-total-tokens", type=int, default=DEFAULT_MAX_TOTAL_TOKENS,
                   help="checked AFTER each call (default %(default)s)")
    p.add_argument("--execute", action="store_true", help="really call Groq (also needs FORTIS_EVAL_LIVE=1)")
    p.add_argument("--price-input-per-mtok", type=float, help="your price per million input tokens")
    p.add_argument("--price-output-per-mtok", type=float, help="your price per million output tokens")
    p.add_argument("--price-currency", help="currency of those prices, e.g. USD")
    p.add_argument("--price-source", help="where the prices come from (URL or document, with its date)")
    return p


def _pricing(args: argparse.Namespace) -> dict | None:
    given = [args.price_input_per_mtok, args.price_output_per_mtok, args.price_currency, args.price_source]
    if all(v is None for v in given):
        return None
    if any(v is None for v in given):
        raise PlanError("pricing needs all of --price-input-per-mtok, --price-output-per-mtok, --price-currency "
                        "and --price-source; cost is never estimated")
    if args.price_input_per_mtok < 0 or args.price_output_per_mtok < 0 or not args.price_source.strip():
        raise PlanError("prices must be non-negative and the source must be named")
    return {"input_per_million_tokens": args.price_input_per_mtok, "output_per_million_tokens":
            args.price_output_per_mtok, "currency": args.price_currency.strip().upper(),
            "source": args.price_source.strip(), "supplied_by": "user"}


def git_state() -> dict:
    """Commit and dirty flag, for the report. Local git only; 'unknown' when unavailable."""
    def run(*cmd: str) -> str | None:
        try:
            done = subprocess.run(["git", *cmd], cwd=REPO_ROOT, capture_output=True, text=True, timeout=5, check=True)
        except (OSError, subprocess.SubprocessError):
            return None
        return done.stdout.strip()
    sha = run("rev-parse", "--short", "HEAD")
    status = run("status", "--porcelain", "--untracked-files=no")
    return {"commit": sha or "unknown", "dirty": None if status is None else bool(status)}


def _agent_versions(agent: str) -> dict:
    from fortis_ai.agents import chatbot, discovery, recommendation

    module = {"discovery": discovery, "recommendation": recommendation, "chatbot": chatbot}[agent]
    versions = {"agent": module.AGENT_VERSION, "prompt": module.PROMPT_VERSION}
    if agent == "recommendation":
        versions["rules"] = recommendation.rules.RULES_VERSION
    return versions


def main(argv: list[str] | None = None, *, out: TextIO | None = None, now: datetime | None = None,
         git: dict | None = None, reports_dir: Path | None = None) -> int:
    out = out or sys.stdout
    args = _parser().parse_args(argv)
    try:
        pricing = _pricing(args)
        chosen = [c.strip() for c in args.cases.split(",") if c.strip()] if args.cases else None
        p = plan(args.agent, chosen, max_cases=args.max_cases, max_calls=args.max_calls)
        if args.max_total_tokens < 1:
            raise PlanError("--max-total-tokens must be positive")
    except PlanError as error:
        print(f"REFUSED: {error}", file=out)
        return 2

    if not args.execute:  # dry run: never reads the key, never builds a client
        print(f"DRY RUN (no model call). Agent: {p.agent}. Cases ({len(p.case_ids)}): {', '.join(p.case_ids)}.\n"
              f"Worst case: {p.worst_case_calls} model call(s) ({CALLS_PER_CASE[p.agent]} per case); "
              f"limits {p.max_calls} calls, {args.max_total_tokens} tokens (checked after each call).\n"
              f"To run for real: {LIVE_FLAG}=1 and GROQ_API_KEY in the environment, plus --execute.", file=out)
        return 0

    if os.environ.get(LIVE_FLAG) != "1":
        print(f"REFUSED: --execute needs {LIVE_FLAG}=1 in the environment.", file=out)
        return 2
    if not (os.environ.get("GROQ_API_KEY") or "").strip():
        print("REFUSED: GROQ_API_KEY is not set (or is blank) in the process environment "
              "(.env is not read by live evaluation).", file=out)
        return 2

    from fortis_ai.config import get_settings

    settings = get_settings(load_dotenv=False)
    secrets = (settings.groq_api_key or "",)
    meter = Meter(max_calls=p.max_calls, max_total_tokens=args.max_total_tokens)
    rows = run_cases(p, settings, meter)
    built = live_report.build(p, rows, meter, settings=settings, now=now or datetime.now(UTC),
                              git=git if git is not None else git_state(), pricing=pricing,
                              agent_versions=_agent_versions(p.agent))
    path = live_report.write(built, secrets, reports_dir or live_report.REPORTS_DIR)
    print(live_report.scrub(summary(built, path), secrets), file=out)
    if meter.stop_reason == "INTERRUPTED":
        return 130  # Ctrl-C: the partial report above was still written
    # 3 = stopped early: an API failure, a refusal, a spent budget, or cases left unrun. A token budget crossed by the
    # very last call leaves nothing unrun, so that run counts as complete.
    stopped_by_failure = meter.stop_reason not in (None, "TOKEN_BUDGET_EXHAUSTED")
    return 3 if stopped_by_failure or built["cases"]["not_run"] else 0


def summary(r: dict[str, Any], path: Path) -> str:
    lines = [r["disclaimer"], "",
             f"{r['agent']}  model {r['configured_model']} (returned: {', '.join(r['operations']['returned_models']) or 'n/a'})",
             f"cases: {json.dumps(r['cases'], sort_keys=True)}  stop_reason: {r['stop_reason']}"]
    titles = {"validator_outcomes": "VALIDATOR OUTCOMES (what Fortis's checks accepted; not factual correctness)",
              "independent_checks": "INDEPENDENT CHECKS (compared with hand-written labels)"}
    for section, metrics in r["metrics"].items():
        lines.append(f"  {titles.get(section, section)}:")
        for name, value in metrics.items():
            if isinstance(value, dict) and "denominator" in value:
                shown = "n/a" if value["value"] is None else f"{value['value']:.1%}"
                lines.append(f"    {name}: {shown} ({value['numerator']}/{value['denominator']}), "
                             f"95% CI {value['wilson95']}")
            else:
                lines.append(f"    {name}: {json.dumps(value, sort_keys=True)}")
    ops = r["operations"]
    lines += [f"  calls: {ops['calls_started']}  latency ms: {json.dumps(ops['latency_ms'], sort_keys=True)}",
              f"  tokens: {json.dumps(ops['tokens'], sort_keys=True)}",
              f"  cost: {json.dumps(r['cost'], sort_keys=True)}", f"report: {path}"]
    return "\n".join(lines)


if __name__ == "__main__":
    raise SystemExit(main())
