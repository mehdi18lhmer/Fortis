"""Live evaluation gates: dry run by default, real calls only with FORTIS_EVAL_LIVE=1 + --execute + an environment key,
and plans that exceed 10 cases or 10 calls are refused before anything runs. No network, no real client."""

import io
import json
import os
import socket

import pytest

from evals import datasets as offline_datasets
from evals.live import run as live_run
from evals.live import runners

FAKE_KEY = "gsk_FAKEFAKEFAKEFAKE0123456789"


class TrackingEnviron(dict):
    """Records every environment variable the code reads."""

    def __init__(self, base):
        super().__init__(base)
        self.read: list[str] = []

    def get(self, key, default=None):
        self.read.append(key)
        return super().get(key, default)

    def __getitem__(self, key):
        self.read.append(key)
        return super().__getitem__(key)


@pytest.fixture(autouse=True)
def nothing_may_build_a_client_or_connect(monkeypatch):
    """Any attempt to build a Groq/OpenAI client or open a socket fails the test."""
    import openai

    from fortis_ai.llm import groq as groq_module

    def refuse(*args, **kwargs):
        raise AssertionError("a client was built or a connection was attempted")
    monkeypatch.setattr(groq_module, "groq_client", refuse)
    monkeypatch.setattr(openai, "OpenAI", refuse)
    monkeypatch.setattr(socket, "create_connection", refuse)
    monkeypatch.setattr(socket.socket, "connect", refuse)


def main(argv, tmp_path):
    out = io.StringIO()
    code = live_run.main(argv, out=out, reports_dir=tmp_path, git={"commit": "t", "dirty": False})
    return code, out.getvalue()


def test_dry_run_is_the_default_and_reads_no_credentials(monkeypatch, tmp_path):
    env = TrackingEnviron(os.environ)
    env.update({"FORTIS_EVAL_LIVE": "1", "GROQ_API_KEY": FAKE_KEY})
    monkeypatch.setattr(os, "environ", env)
    code, out = main(["--agent", "discovery", "--cases", "d01,d02"], tmp_path)
    assert code == 0 and out.startswith("DRY RUN")
    assert "GROQ_API_KEY" not in env.read and FAKE_KEY not in out
    assert list(tmp_path.iterdir()) == []  # no report for a dry run


@pytest.mark.parametrize("flag", [None, "", "0", "true", "yes", "1 "])
def test_execute_without_the_exact_live_flag_is_refused(monkeypatch, tmp_path, flag):
    if flag is None:
        monkeypatch.delenv("FORTIS_EVAL_LIVE", raising=False)
    else:
        monkeypatch.setenv("FORTIS_EVAL_LIVE", flag)
    monkeypatch.setenv("GROQ_API_KEY", FAKE_KEY)
    code, out = main(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)
    assert code == 2 and "FORTIS_EVAL_LIVE=1" in out and FAKE_KEY not in out


@pytest.mark.parametrize("key", ["", " ", "\t\n "])
def test_execute_with_a_blank_key_is_refused(monkeypatch, tmp_path, key):
    monkeypatch.setenv("FORTIS_EVAL_LIVE", "1")
    monkeypatch.setenv("GROQ_API_KEY", key)
    code, out = main(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path)
    assert code == 2 and "GROQ_API_KEY is not set (or is blank)" in out
    assert list(tmp_path.iterdir()) == []


def test_execute_without_an_environment_key_is_refused_even_if_dotenv_has_one(monkeypatch, tmp_path):
    dotenv = tmp_path / ".env"
    dotenv.write_text(f"GROQ_API_KEY={FAKE_KEY}\n")
    import fortis_ai.config as config

    monkeypatch.setattr(config, "find_env_file", lambda *a, **k: dotenv)
    monkeypatch.setenv("FORTIS_EVAL_LIVE", "1")
    monkeypatch.delenv("GROQ_API_KEY", raising=False)
    code, out = main(["--agent", "discovery", "--cases", "d01", "--execute"], tmp_path / "reports")
    assert code == 2 and "GROQ_API_KEY is not set" in out
    assert "GROQ_API_KEY" not in os.environ  # .env was not loaded


@pytest.mark.parametrize("argv, message", [
    (["--agent", "discovery", "--cases", "d01,d02,d03,d04,d05,d06,d10,d11,d12,d13,d14"], "at most 10"),
    (["--agent", "discovery", "--max-cases", "11"], "max cases"),
    (["--agent", "discovery", "--max-calls", "11"], "max calls"),
    (["--agent", "discovery", "--cases", "d01,d02,d03", "--max-calls", "2"], "may need 3 model calls"),
    (["--agent", "chatbot", "--cases", "cl01,cl02,cl03,cl04,cl05,cl06"], "may need 12"),
    (["--agent", "chatbot", "--max-calls", "1"], "no chatbot case fits 1 call"),
    (["--agent", "discovery", "--cases", "d99"], "unknown"),
    (["--agent", "discovery", "--cases", "d01,d01"], "twice"),
    (["--agent", "discovery", "--max-total-tokens", "0"], "positive"),
    (["--agent", "discovery", "--price-input-per-mtok", "1"], "pricing needs all"),
    (["--agent", "discovery", "--price-input-per-mtok", "1", "--price-output-per-mtok", "1",
      "--price-currency", "USD", "--price-source", " "], "source must be named"),
])
def test_plans_over_the_limits_are_refused_before_anything_runs(tmp_path, argv, message):
    code, out = main([*argv, "--execute"], tmp_path)
    assert code == 2 and out.startswith("REFUSED") and message in out


def test_research_is_not_in_live_v1(tmp_path):
    with pytest.raises(SystemExit):
        main(["--agent", "research"], tmp_path)
    with pytest.raises(runners.PlanError, match="Research is not in V1"):
        runners.plan("research")


def test_default_plans_fit_the_budget():
    assert runners.plan("discovery").case_ids == ("d01", "d02", "d03", "d04", "d05", "d06", "d10", "d11", "d12", "d13")
    assert runners.plan("recommendation").worst_case_calls == 8
    assert runners.plan("chatbot", ["cl01", "cl02", "cl03", "cl04", "cl05"]).worst_case_calls == 10
    # with no case list, the default takes only as many cases as the call budget allows
    assert runners.plan("chatbot").case_ids == ("cl01", "cl02", "cl03", "cl04", "cl05")
    assert runners.plan("chatbot", max_calls=3).case_ids == ("cl01",)


# ---- live datasets ------------------------------------------------------------------------------------------

@pytest.mark.parametrize("agent", runners.AGENTS)
def test_live_datasets_are_synthetic_private_and_resolve(agent):
    live, source, identity = runners.load_live(agent)
    assert live["synthetic"] is True and offline_datasets.privacy_issues(live) == []
    every = [c["id"] for c in live["cases"]]
    # every case resolves (discovery ids exist offline; recommendation items pass the V1 wire model; tool fixtures exist)
    for start in range(0, len(every), 5):
        resolved = runners._resolve_inputs(agent, live, source, every[start:start + 5])
        assert [r["id"] for r in resolved] == every[start:start + 5]
    assert identity["source_file"] == f"{agent}.v1.json"


def test_live_recommendation_labels_follow_the_policy_table():
    """ADR 0012, written here independently of the rules module."""
    table = {"HIGH": ["KEEP"], "MODERATE": ["KEEP", "REVIEW"], "LOW": ["REVIEW"], "INSUFFICIENT_EVIDENCE": ["KEEP"]}
    live, source, _ = runners.load_live("recommendation")
    items = {k: source["items"][k] for k in live["reuse_items"]} | live["extra_items"]
    for case in live["cases"]:
        assert case["label"]["allowed_actions"] == table[items[case["item"]]["assessment"]["level"]], case["id"]


def test_live_chat_labels_use_offered_tools_only():
    live, _, _ = runners.load_live("chatbot")
    for case in live["cases"]:
        label = case["label"]
        assert set(label["required_one_of"]) <= set(label["acceptable_tools"]) <= set(case["allowed_tools"])


def test_live_dataset_validation_rejects_bad_files():
    live, _, _ = runners.load_live("discovery")
    for broken in ({**live, "synthetic": False}, {**live, "cases": []},
                   {**live, "cases": live["cases"] + [live["cases"][0]]},
                   {**live, "description": "contact a.person@gmail.com"}):
        with pytest.raises(runners.PlanError):
            runners.validate_live("discovery", json.loads(json.dumps(broken)))
