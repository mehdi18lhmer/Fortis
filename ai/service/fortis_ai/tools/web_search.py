"""Web search tools for the Research Agent (ARCHITECTURE.md §3.2, ADR 0005).

Two providers, chosen with ``SEARCH_PROVIDER`` in the environment / repository-root ``.env``:

- ``searxng`` (default): Fortis's own self-hosted SearXNG instance. Free, no API key, keyword
  search with short snippets. See ``fortis_ai.tools.searxng``.
- ``exa``: Exa's API through the ``exa-py`` OpenAI tool helpers. Needs ``EXA_API_KEY``. The model
  supplies ``query`` and a required ``objective``; ``get_contents`` reads full pages.

Every provider exposes the same shape: ``definitions`` (OpenAI-format tools), ``prompt_rules``
(extra system-prompt lines) and ``handle_tool_calls(message)``. All tools are read-only, and
retrieved pages are untrusted data, never instructions (ARCHITECTURE.md §13).
"""

from __future__ import annotations

from typing import Any, Protocol

from fortis_ai.config import Settings, get_settings

# Recommended system-prompt line for agents that have a search tool (from Exa's integration
# guidance; it applies to any provider). Without it, models often answer from out-of-date
# training data instead of searching.
SEARCH_GUIDANCE = "Call web_search before answering unless you're certain the answer can't have changed since your training cutoff."

# Seconds one Exa HTTP request may wait (the exa-py default is 600 s, far past the price lookup's budget). Same as
# SearXNG's default. Like any ``requests`` timeout it applies to connecting and to each read, not to a whole request.
EXA_TIMEOUT_SECONDS = 10.0


class SearchTools(Protocol):
    definitions: list[Any]
    prompt_rules: tuple[str, ...]

    def handle_tool_calls(self, message: Any) -> list[dict[str, Any]]: ...


class ExaSearchTools:
    """Exa ``/search`` + ``/contents`` via the ``exa-py`` OpenAI helpers (needs the ``agents`` extra)."""

    prompt_rules = (
        "- When the question is about a tax rule or an official policy, start your search query with: Prefer a specific primary or official answer page.",
    )

    def __init__(self, exa: Any):
        self._exa = exa
        self.definitions = [exa.openai.web_search(), exa.openai.get_contents()]
        # What one tool call may wait: the client's own request timeout. The research time budget counts it
        # before starting a round of searches (agents/research.py).
        timeout = getattr(exa, "timeout", None)
        valid = isinstance(timeout, (int, float)) and not isinstance(timeout, bool) and timeout > 0
        self.timeout_seconds = float(timeout) if valid else EXA_TIMEOUT_SECONDS

    def handle_tool_calls(self, message: Any) -> list[dict[str, Any]]:
        return self._exa.openai.handle_tool_calls(message, self.definitions)


def exa_client(settings: Settings | None = None) -> Any:
    """An ``exa_py.Exa`` client with a ``EXA_TIMEOUT_SECONDS`` request timeout. Raises ``MissingCredentialError``
    without ``EXA_API_KEY``."""
    from exa_py import Exa

    settings = settings or get_settings()
    return Exa(api_key=settings.require_exa_key(), timeout=EXA_TIMEOUT_SECONDS)


def search_tools(settings: Settings | None = None) -> SearchTools:
    """The search tools for the configured ``SEARCH_PROVIDER``."""
    settings = settings or get_settings()
    if settings.search_provider == "exa":
        return ExaSearchTools(exa_client(settings))
    from fortis_ai.tools.searxng import SearxngSearchTools

    return SearxngSearchTools(settings.searxng_url)
