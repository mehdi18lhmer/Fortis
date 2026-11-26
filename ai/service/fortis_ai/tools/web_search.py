"""Exa web search as a tool for the Research Agent (ARCHITECTURE.md §3.2, ADR 0005).

Uses the ``exa-py`` OpenAI tool helpers, which work with Groq's OpenAI-compatible API:

- ``web_search``: the model supplies ``query`` and a required ``objective``; the helper runs Exa
  ``/search`` with ``type="auto"`` and ``contents={"highlights": True}`` (the recommended request).
- ``get_contents``: reads pages the model already has URLs for (Exa ``/contents``).

Both are read-only. Retrieved pages are untrusted data, never instructions (ARCHITECTURE.md §13).
Requires the optional ``agents`` dependencies: ``pip install -e ".[agents]"``.
"""

from __future__ import annotations

from typing import Any

from fortis_ai.config import Settings, get_settings

# Exa's recommended system-prompt line for agents that have a search tool. Without it, models
# often answer from out-of-date training data instead of searching.
SEARCH_GUIDANCE = "Call web_search before answering unless you're certain the answer can't have changed since your training cutoff."


def exa_client(settings: Settings | None = None) -> Any:
    """An ``exa_py.Exa`` client. Raises ``MissingCredentialError`` without ``EXA_API_KEY``."""
    from exa_py import Exa

    settings = settings or get_settings()
    return Exa(api_key=settings.require_exa_key())


def research_tools(exa: Any) -> list[Any]:
    """OpenAI-format tool definitions for the Research Agent: ``web_search`` and ``get_contents``."""
    return [exa.openai.web_search(), exa.openai.get_contents()]
