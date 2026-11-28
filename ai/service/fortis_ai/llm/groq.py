"""One shared Groq client for every agent role (ARCHITECTURE.md §3, ADR 0004).

Groq exposes an OpenAI-compatible Chat Completions API, so the ``openai`` SDK talks to it with a
different base URL. Requires the optional ``agents`` dependencies: ``pip install -e ".[agents]"``.
"""

from __future__ import annotations

from typing import Any

from fortis_ai.config import GROQ_BASE_URL, Settings, get_settings


def groq_client(settings: Settings | None = None, *, timeout_seconds: float = 30.0) -> Any:
    """An ``openai.OpenAI`` client pointed at Groq. Raises ``MissingCredentialError`` without ``GROQ_API_KEY``."""
    from openai import OpenAI

    settings = settings or get_settings()
    return OpenAI(api_key=settings.require_groq_key(), base_url=GROQ_BASE_URL, timeout=timeout_seconds, max_retries=2)
