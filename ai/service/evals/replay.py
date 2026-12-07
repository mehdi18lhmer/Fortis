"""Replay doubles: a model client that answers from the dataset, and HTTP stand-ins for search and pages.

Nothing here opens a socket. The agents receive these in place of Groq, SearXNG's HTTP opener and the page reader's
opener, so their real processing and validation code runs on the recorded inputs.
"""

from __future__ import annotations

import io
import json
from types import SimpleNamespace
from typing import Any


class ReplayExhausted(AssertionError):
    """The agent called the model more often than the case recorded: the case or the agent changed."""


def text_reply(content: str | None) -> SimpleNamespace:
    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=content, tool_calls=None),
                                                    finish_reason="stop")])


def tool_reply(calls: list[dict[str, Any]]) -> SimpleNamespace:
    """``calls``: [{"id", "name", "arguments": dict or raw string}] as the model would send them."""
    tool_calls = [SimpleNamespace(id=c.get("id"), type="function", function=SimpleNamespace(
        name=c.get("name"),
        arguments=c["arguments"] if isinstance(c.get("arguments"), str) else json.dumps(c.get("arguments", {}))))
        for c in calls]
    return SimpleNamespace(choices=[SimpleNamespace(message=SimpleNamespace(content=None, tool_calls=tool_calls),
                                                    finish_reason="tool_calls")])


def reply(recorded: dict[str, Any]) -> SimpleNamespace:
    """One recorded model turn: {"content": str} | {"json": obj} | {"tool_calls": [...]}."""
    if "tool_calls" in recorded:
        return tool_reply(recorded["tool_calls"])
    if "json" in recorded:
        return text_reply(json.dumps(recorded["json"], ensure_ascii=False))
    return text_reply(recorded.get("content"))


class ReplayClient:
    """An OpenAI-compatible client that returns the recorded turns in order and keeps every request."""

    def __init__(self, turns: list[dict[str, Any]]):
        self._turns = [reply(t) for t in turns]
        self.requests: list[dict[str, Any]] = []
        self.chat = SimpleNamespace(completions=SimpleNamespace(create=self._create))

    def _create(self, **request: Any) -> SimpleNamespace:
        self.requests.append(request)
        if not self._turns:
            raise ReplayExhausted("the agent asked the model for more turns than the case recorded")
        return self._turns.pop(0)

    @property
    def unused_turns(self) -> int:
        return len(self._turns)

    def sent_text(self) -> str:
        """Everything the agent sent to the model, as one string (for privacy checks)."""
        return json.dumps(self.requests, ensure_ascii=False, default=str)


class SearchOpener:
    """Stands in for ``urllib.request.urlopen`` inside the real ``SearxngSearchTools``: returns recorded results."""

    def __init__(self, results: list[dict[str, Any]]):
        self.payload = {"results": results}
        self.queries = 0

    def __call__(self, request: Any, timeout: float) -> io.BytesIO:
        self.queries += 1
        return io.BytesIO(json.dumps(self.payload).encode("utf-8"))


class _PageResponse(io.BytesIO):
    def __init__(self, text: str):
        super().__init__(text.encode("utf-8"))
        self.headers = {"Content-Type": "text/plain; charset=utf-8"}

    def __enter__(self) -> _PageResponse:
        return self

    def __exit__(self, *exc: object) -> None:
        self.close()


class PageOpener:
    """Stands in for the page reader's opener inside the real ``fetch_text``: recorded pages, or unreachable."""

    def __init__(self, pages: dict[str, str | None]):
        self.pages = pages
        self.fetched: list[str] = []

    def __call__(self, request: Any, timeout: float) -> _PageResponse:
        url = request.full_url
        self.fetched.append(url)
        text = self.pages.get(url)
        if text is None:
            raise OSError("page not recorded or unreachable")
        return _PageResponse(text)
