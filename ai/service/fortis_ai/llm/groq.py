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


def rate_limit_wait(error: BaseException, default_seconds: float = 1.0) -> float | None:
    """Seconds Groq asks us to wait (its ``retry-after`` header) when ``error`` is a 429; ``None`` for other errors.

    A 429 without a usable header gives ``default_seconds``."""
    if getattr(error, "status_code", None) != 429:
        return None
    headers = getattr(getattr(error, "response", None), "headers", None) or {}
    try:
        wait = float(headers.get("retry-after"))
    except (TypeError, ValueError):
        return default_seconds
    return wait if wait >= 0 else default_seconds
