"""Reads one official web page for the price check (ARCHITECTURE.md §3.2: "Retrieval adapters, not the
model, fetch the original pages"). Deterministic code calls it, never the model.

Safety: HTTPS only, and only hosts the caller allows (the provider's official domains). A redirect to
any other host is refused, so the fetch cannot be steered to an internal or unrelated address. The
body is capped and reduced to text. Failures return ``None`` (the price then stays unverified).

PDFs are read only when the caller asks (``accept_pdf``: the VAT lookup, ADR 0017). Morocco's VAT rate, for one, is
published only in the tax code PDF. A PDF from the internet is untrusted input to a parser, so its text is extracted
in a separate Python process (``pdf_to_text``) that is killed when its time is up. A malformed file can neither hang
nor crash the service. The file is capped at ``PDF_MAX_BYTES`` and ``PDF_MAX_PAGES``.
"""

from __future__ import annotations

import html
import re
import subprocess
import sys
import urllib.error
import urllib.request
from collections.abc import Callable
from typing import Any
from urllib.parse import urlsplit

MAX_BYTES = 1_500_000
TIMEOUT_SECONDS = 10.0

PDF_MAX_BYTES = 12_000_000  # Morocco's tax code (668 pages) is 5.7 MB
PDF_MAX_PAGES = 1_000
PDF_SECONDS = 20.0  # text extraction; the whole tax code takes about 8 s
PDF_MAX_CHARS = 3_000_000
PDF_KILL_GRACE_SECONDS = 5.0  # past its own time limit, the extraction process is killed

# Run in a fresh interpreter (-I: no user site, no current directory on the path), reading the PDF on stdin and
# writing each page's text followed by a form feed. It stops on its own at the page or time limit.
_PDF_SCRIPT = r"""
import io, sys, time
import pypdf
max_pages, seconds = int(sys.argv[1]), float(sys.argv[2])
started = time.monotonic()
reader = pypdf.PdfReader(io.BytesIO(sys.stdin.buffer.read()))
out = sys.stdout
for number, page in enumerate(reader.pages):
    if number >= max_pages or time.monotonic() - started > seconds:
        break
    try:
        text = page.extract_text() or ""
    except Exception:
        continue
    out.write(text)
    out.write("\n\f\n")
"""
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


def pdf_to_text(body: bytes, *, max_pages: int = PDF_MAX_PAGES, seconds: float = PDF_SECONDS) -> str | None:
    """The text of a PDF, pages separated by form feeds, or None when it is not a PDF or cannot be read in time.

    A PDF bigger than the time allows gives the text of its first pages (the extraction stops on its own); a process
    that does not stop is killed and gives nothing."""
    if not body.startswith(b"%PDF-") or seconds <= 0:
        return None
    try:
        done = subprocess.run(
            [sys.executable, "-I", "-c", _PDF_SCRIPT, str(max_pages), str(seconds)],
            input=body, capture_output=True, timeout=seconds + PDF_KILL_GRACE_SECONDS, check=False)
    except (subprocess.TimeoutExpired, OSError):
        return None
    if done.returncode != 0:
        return None
    text = done.stdout.decode("utf-8", errors="replace")[:PDF_MAX_CHARS]
    return text if text.strip() else None


def _is_pdf(url: str, content_type: str) -> bool:
    return "application/pdf" in content_type or (
        "octet-stream" in content_type and urlsplit(url).path.lower().endswith(".pdf"))


def fetch_text(url: str, allowed: Callable[[str], bool], *, opener: Any | None = None, accept_pdf: bool = False,
               pdf_seconds: float | Callable[[], float] = PDF_SECONDS) -> str | None:
    """The page's text, or None when not allowed, unreachable, not HTML/text (or PDF, when ``accept_pdf``), or
    unreadable. ``pdf_seconds`` is the time a PDF's text extraction may take; a function is asked once the file is
    downloaded, so the download time is not counted twice."""
    if not host_allowed(url, allowed):
        return None
    open_url = opener or urllib.request.build_opener(_SameAllowlistRedirects(allowed)).open
    accept = "text/html,text/plain" + (",application/pdf" if accept_pdf else "")
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT, "Accept": accept})
    try:
        with open_url(request, timeout=TIMEOUT_SECONDS) as response:
            content_type = (response.headers.get("Content-Type") or "").lower()
            pdf = accept_pdf and _is_pdf(url, content_type)
            if not pdf and content_type and "html" not in content_type and "text/plain" not in content_type:
                return None
            body = response.read((PDF_MAX_BYTES if pdf else MAX_BYTES) + 1)
    except (urllib.error.URLError, TimeoutError, OSError, ValueError):
        return None
    if pdf:
        # A cut PDF cannot be parsed (its index is at the end), so a too-big file gives nothing.
        if len(body) > PDF_MAX_BYTES:
            return None
        return pdf_to_text(body, seconds=pdf_seconds() if callable(pdf_seconds) else pdf_seconds)
    if len(body) > MAX_BYTES:
        body = body[:MAX_BYTES]
    return html_to_text(body.decode("utf-8", errors="replace"))
