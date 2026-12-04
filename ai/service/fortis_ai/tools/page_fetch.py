"""Reads one official web page for the price check (ARCHITECTURE.md §3.2: "Retrieval adapters, not the
model, fetch the original pages"). Deterministic code calls it, never the model.

Safety: HTTPS only, and only hosts the caller allows (the provider's official domains). A redirect to
any other host is refused, so the fetch cannot be steered to an internal or unrelated address. The
body is capped and reduced to text. Failures return ``None`` (the price then stays unverified).
"""

from __future__ import annotations

import html
import re
import urllib.error
import urllib.request
from collections.abc import Callable
from typing import Any
from urllib.parse import urlsplit

MAX_BYTES = 1_500_000
TIMEOUT_SECONDS = 10.0
USER_AGENT = "Mozilla/5.0 (compatible; FortisPriceCheck/1.0)"

_DROP_BLOCKS = re.compile(r"(?is)<(script|style|noscript|svg|head)[^>]*>.*?</\1>")
_BREAKS = re.compile(r"(?i)<\s*(br|/p|/div|/tr|/li|/h[1-6]|/td|/th|/section)\s*/?>")
_TAGS = re.compile(r"(?s)<[^>]+>")
_SPACES = re.compile(r"[ \t\r\f\v  ]+")


def html_to_text(markup: str) -> str:
    text = _DROP_BLOCKS.sub(" ", markup)
    text = _BREAKS.sub("\n", text)
    text = _TAGS.sub(" ", text)
    text = html.unescape(text)
    lines = (_SPACES.sub(" ", line).strip() for line in text.splitlines())
    return "\n".join(line for line in lines if line)


def host_allowed(url: str, allowed: Callable[[str], bool]) -> bool:
    parts = urlsplit(url)
    return parts.scheme == "https" and bool(parts.hostname) and parts.username is None and allowed(parts.hostname)


class _SameAllowlistRedirects(urllib.request.HTTPRedirectHandler):
    def __init__(self, allowed: Callable[[str], bool]):
        self._allowed = allowed

    def redirect_request(self, req: Any, fp: Any, code: int, msg: str, headers: Any, newurl: str) -> Any:
        if not host_allowed(newurl, self._allowed):
            return None  # urllib then raises HTTPError for the 3xx: treated as a failed fetch
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch_text(url: str, allowed: Callable[[str], bool], *, opener: Any | None = None) -> str | None:
    """The page's text, or None when not allowed, unreachable, not HTML/text, or unreadable."""
    if not host_allowed(url, allowed):
        return None
    open_url = opener or urllib.request.build_opener(_SameAllowlistRedirects(allowed)).open
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": "text/html,text/plain"})
    try:
        with open_url(request, timeout=TIMEOUT_SECONDS) as response:
            content_type = (response.headers.get("Content-Type") or "").lower()
            if content_type and "html" not in content_type and "text/plain" not in content_type:
                return None
            body = response.read(MAX_BYTES + 1)
    except (urllib.error.URLError, TimeoutError, OSError, ValueError):
        return None
    if len(body) > MAX_BYTES:
        body = body[:MAX_BYTES]
    return html_to_text(body.decode("utf-8", errors="replace"))
