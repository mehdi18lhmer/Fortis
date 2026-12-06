"""Load and check the offline evaluation datasets (``evals/datasets/*.json``).

Every dataset is SYNTHETIC and hand-labelled. A case's ``expected`` block says what SHOULD happen according to the
architecture's rules (ARCHITECTURE.md §10, §19, ADRs 0007, 0009, 0012), written before the case was run and never
copied from the code's output. When the code does something else, the case keeps its label and carries a
``known_divergence`` note explaining the gap: the report then counts it as a miss, and the gap stays visible.
"""

from __future__ import annotations

import hashlib
import json
import re
from pathlib import Path
from typing import Any

DATASETS = Path(__file__).resolve().parent / "datasets"
AGENTS = ("discovery", "research", "recommendation", "chatbot")
VERSION = "v1"

_CASE_KEYS = {
    "discovery": {"receipt", "model_reply", "label"},
    "research": {"provider", "plan", "country", "search_results", "pages", "extraction", "label"},
    "recommendation": {"item", "reply", "label"},
    "chatbot": {"question", "allowed_tools", "rounds", "model_reply", "label"},
}
_COMMON_KEYS = {"id", "description", "label_rationale", "known_divergence"}

# Privacy: only reserved example domains (RFC 2606 / 6761), only obviously synthetic ids, no key-shaped strings, and
# long digit runs only when the case declares them as synthetic sensitive values (redaction tests).
_EMAIL = re.compile(r"[A-Za-z0-9._%+-]+@([A-Za-z0-9.-]+\.[A-Za-z]{2,})")
_ALLOWED_EMAIL_DOMAIN = re.compile(r"(?:^|\.)(?:example\.(?:com|org|net)|[a-z0-9-]+\.(?:invalid|test))$")
_UUID = re.compile(r"[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
_SYNTHETIC_UUID = "00000000-0000-4000-8000-"
_KEY = re.compile(r"\b(?:sk|gsk|exa|pk|rk)[-_][A-Za-z0-9]{12,}|(?i:bearer)\s+[A-Za-z0-9._-]{12,}|AKIA[0-9A-Z]{16}")
_DIGIT_RUN = re.compile(r"(?<!\d)(?:\d[ -]?){9,}(?!\d)")


class DatasetError(ValueError):
    """A dataset file is malformed, unlabelled or not synthetic."""


def path_for(agent: str) -> Path:
    if agent not in AGENTS:
        raise DatasetError(f"unknown agent {agent!r}")
    return DATASETS / f"{agent}.{VERSION}.json"


def load(agent: str) -> dict[str, Any]:
    """The dataset for ``agent``, checked (structure, unique ids, labels, privacy)."""
    path = path_for(agent)
    raw = path.read_bytes()
    data = json.loads(raw.decode("utf-8"))
    validate(agent, data)
    data["_sha256"] = hashlib.sha256(raw).hexdigest()
    return data


def validate(agent: str, data: Any) -> None:
    if not isinstance(data, dict):
        raise DatasetError("a dataset is a JSON object")
    if data.get("dataset") != agent or data.get("version") != VERSION or data.get("synthetic") is not True:
        raise DatasetError(f"{agent}: header must say dataset={agent}, version={VERSION}, synthetic=true")
    cases = data.get("cases")
    if not isinstance(cases, list) or not cases:
        raise DatasetError(f"{agent}: no cases")
    seen: set[str] = set()
    for case in cases:
        if not isinstance(case, dict):
            raise DatasetError(f"{agent}: a case is a JSON object")
        missing = (_COMMON_KEYS | _CASE_KEYS[agent]) - case.keys()
        case_id = case.get("id")
        if missing:
            raise DatasetError(f"{agent}/{case_id}: missing {sorted(missing)}")
        if not isinstance(case_id, str) or not re.fullmatch(r"[a-z]{1,3}\d{2,3}", case_id) or case_id in seen:
            raise DatasetError(f"{agent}: bad or duplicate id {case_id!r}")
        seen.add(case_id)
        if not str(case["label_rationale"]).strip():
            raise DatasetError(f"{agent}/{case_id}: every label needs a rationale")
        divergence = case["known_divergence"]
        if divergence is not None and not (isinstance(divergence, str) and divergence.strip()):
            raise DatasetError(f"{agent}/{case_id}: known_divergence is null or an explanation")
        # A known gap is pinned to the exact failure it documents; a case without a gap must not carry one.
        if divergence is not None and not (isinstance(case.get("expected_observed"), dict)
                                           and case["expected_observed"]):
            raise DatasetError(f"{agent}/{case_id}: a known_divergence needs its exact expected_observed result")
        if divergence is None and "expected_observed" in case:
            raise DatasetError(f"{agent}/{case_id}: expected_observed is only for a known_divergence")
        allowed_missing = case.get("label", {}).get("acceptable_missing", [])
        if agent == "discovery" and not set(allowed_missing) <= set(case["label"].get("fields", {})):
            raise DatasetError(f"{agent}/{case_id}: acceptable_missing names an unknown field")
        privacy_problems = privacy_issues(case)
        if privacy_problems:
            raise DatasetError(f"{agent}/{case_id}: {privacy_problems[0]}")
    # Blocks shared by the cases (recommendation items, chatbot tool_results, descriptions) are checked too.
    shared_problems = privacy_issues({k: v for k, v in data.items() if k not in ("cases", "_sha256")})
    if shared_problems:
        raise DatasetError(f"{agent} (shared data): {shared_problems[0]}")


def privacy_issues(case: dict[str, Any]) -> list[str]:
    """Reasons this case may hold real personal data or a secret (empty when it is clean)."""
    declared = [str(v) for v in case.get("synthetic_sensitive_values", [])]
    text = json.dumps(case, ensure_ascii=False)
    for value in declared:
        text = text.replace(value, "")
    issues = []
    for domain in _EMAIL.findall(text):
        if not _ALLOWED_EMAIL_DOMAIN.search(domain.lower()):
            issues.append(f"e-mail at a non-reserved domain: {domain}")
    for uuid in _UUID.findall(text):
        if not uuid.startswith(_SYNTHETIC_UUID):
            issues.append(f"non-synthetic id: {uuid}")
    if _KEY.search(text):
        issues.append("looks like an API key or token")
    without_ids = _UUID.sub("", text)
    for run in _DIGIT_RUN.findall(without_ids):
        if not re.fullmatch(r"\d{4}-\d{2}-\d{2}", run.strip()):
            issues.append(f"undeclared long digit run (phone or card number?): {run.strip()}")
    return issues
