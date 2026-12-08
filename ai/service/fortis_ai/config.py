"""Server-side settings for the LLM agents and their tools (ARCHITECTURE.md §2, ADR 0004, ADR 0005).

Secrets and the web search provider (``SEARCH_PROVIDER``: searxng or exa) come from the environment. For local development they can live in the repository-root
``.env`` file, which git ignores. Values already set in the environment always win over ``.env``.
The deterministic analyzers never read settings; only the agent layer does.
"""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path

GROQ_BASE_URL = "https://api.groq.com/openai/v1"
DEFAULT_SEARXNG_URL = "http://localhost:8888"
SEARCH_PROVIDERS = ("searxng", "exa")

# Time budget of one official price lookup (agents/deadline.py). It must stay below the backend's read timeout
# for POST /v1/research/lookup (fortis.research.lookup-timeout, 150 s), with room for one step to overrun.
DEFAULT_RESEARCH_LOOKUP_DEADLINE_SECONDS = 120.0
RESEARCH_LOOKUP_DEADLINE_RANGE = (10.0, 140.0)
# The VAT lookup (ADR 0017) runs at most monthly in the background and may read a tax code PDF (Morocco's: ~7 s to
# download, ~8 s to read), so it gets a longer budget, below the backend's fortis.research.tax-lookup-timeout (240 s).
DEFAULT_RESEARCH_TAX_DEADLINE_SECONDS = 200.0
RESEARCH_TAX_DEADLINE_RANGE = (10.0, 230.0)

# Defaults from ARCHITECTURE.md §2. Model IDs are configuration, never hard-coded elsewhere.
_DEFAULT_MODELS = {
    "discovery": "openai/gpt-oss-120b",
    "research": "openai/gpt-oss-120b",
    "recommendation": "openai/gpt-oss-120b",
    "chat": "openai/gpt-oss-20b",
}


class MissingCredentialError(RuntimeError):
    """A required API key is not configured. The message names the variable, never its value."""


def parse_env_file(text: str) -> dict[str, str]:
    """Parse ``KEY=value`` lines. Blank lines and ``#`` comments are ignored; surrounding quotes are stripped."""
    values: dict[str, str] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        if key.startswith("export "):
            key = key[len("export ") :].strip()
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        if key:
            values[key] = value
    return values


def find_env_file(start: Path | None = None) -> Path | None:
    """The nearest ``.env`` in ``start`` or one of its parents (the repository root in development)."""
    here = (start or Path.cwd()).resolve()
    for folder in (here, *here.parents):
        candidate = folder / ".env"
        if candidate.is_file():
            return candidate
    return None


def load_env(path: Path | None = None) -> None:
    """Copy values from ``.env`` into ``os.environ`` without overriding variables that are already set."""
    env_file = path or find_env_file()
    if env_file is None:
        return
    for key, value in parse_env_file(env_file.read_text(encoding="utf-8")).items():
        if value and not os.environ.get(key):
            os.environ[key] = value


@dataclass(frozen=True)
class Settings:
    groq_api_key: str | None
    exa_api_key: str | None
    models: dict[str, str]
    search_provider: str = "searxng"
    searxng_url: str = DEFAULT_SEARXNG_URL
    research_lookup_deadline_seconds: float = DEFAULT_RESEARCH_LOOKUP_DEADLINE_SECONDS
    research_tax_deadline_seconds: float = DEFAULT_RESEARCH_TAX_DEADLINE_SECONDS

    def model_for(self, role: str) -> str:
        return self.models[role]

    def require_groq_key(self) -> str:
        if not self.groq_api_key:
            raise MissingCredentialError("GROQ_API_KEY is not set. Add it to the repository-root .env file.")
        return self.groq_api_key

    def require_exa_key(self) -> str:
        if not self.exa_api_key:
            raise MissingCredentialError("EXA_API_KEY is not set. Add it to the repository-root .env file.")
        return self.exa_api_key


def get_settings(*, load_dotenv: bool = True) -> Settings:
    """Read settings from the environment (after loading ``.env`` unless ``load_dotenv`` is False)."""
    if load_dotenv:
        load_env()
    models = {role: os.environ.get(f"GROQ_MODEL_{role.upper()}") or default for role, default in _DEFAULT_MODELS.items()}
    provider = (os.environ.get("SEARCH_PROVIDER") or "searxng").strip().lower()
    if provider not in SEARCH_PROVIDERS:
        raise ValueError(f"SEARCH_PROVIDER must be one of {', '.join(SEARCH_PROVIDERS)}")
    return Settings(
        groq_api_key=os.environ.get("GROQ_API_KEY") or None,
        exa_api_key=os.environ.get("EXA_API_KEY") or None,
        models=models,
        search_provider=provider,
        searxng_url=os.environ.get("SEARXNG_URL") or DEFAULT_SEARXNG_URL,
        research_lookup_deadline_seconds=_lookup_deadline(os.environ.get("RESEARCH_LOOKUP_DEADLINE_SECONDS")),
        research_tax_deadline_seconds=_lookup_deadline(os.environ.get("RESEARCH_TAX_DEADLINE_SECONDS"),
                                                       "RESEARCH_TAX_DEADLINE_SECONDS", DEFAULT_RESEARCH_TAX_DEADLINE_SECONDS,
                                                       RESEARCH_TAX_DEADLINE_RANGE),
    )


def _lookup_deadline(raw: str | None, name: str = "RESEARCH_LOOKUP_DEADLINE_SECONDS",
                     default: float = DEFAULT_RESEARCH_LOOKUP_DEADLINE_SECONDS,
                     allowed: tuple[float, float] = RESEARCH_LOOKUP_DEADLINE_RANGE) -> float:
    """A lookup's time budget from the environment: unset = the default; otherwise a number within the allowed range."""
    if raw is None or not raw.strip():
        return default
    low, high = allowed
    try:
        value = float(raw)
    except ValueError:
        value = float("nan")
    if not low <= value <= high:  # also refuses nan and inf
        raise ValueError(f"{name} must be a number of seconds from {low:g} to {high:g}")
    return value
