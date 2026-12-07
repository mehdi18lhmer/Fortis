"""SearXNG web search as a tool for the Research Agent (ARCHITECTURE.md §3.2, ADR 0005).

SearXNG is self-hosted and has no API key: Fortis runs a private instance (``pnpm infra:up``,
reachable only on 127.0.0.1) and calls its JSON API: ``GET /search?q=...&format=json``.
It returns titles, URLs and short snippets from the search engines it queries; it does not
return full page contents.

Standard library only. Read-only. Results are untrusted data, never instructions.
"""

from __future__ import annotations

import json
import urllib.error
import urllib.parse
import urllib.request
from typing import Any, Callable

TOOL_NAME = "web_search"
DEFAULT_MAX_RESULTS = 8
SNIPPET_CHARS = 500

TOOL_DEFINITION = {
    "type": "function",
    "function": {
        "name": TOOL_NAME,
        "description": (
            "Search the live web and return the most relevant pages (title, URL, short snippet). "
            "Use it for current prices, plans and policies beyond your training data."
        ),
        "parameters": {
            "type": "object",
            "properties": {
                "query": {
                    "type": "string",
                    "description": "Keyword search query. Use site:example.com to search one official website.",
                }
            },
            "required": ["query"],
        },
    },
}

# Extra system-prompt rules for this provider (keyword search, snippets only).
PROMPT_RULES = (
    "- web_search is a keyword search that returns short snippets. To search a provider's own website, add site:<official domain> to the query.",
    "- Snippets can be incomplete or out of date. If a snippet does not clearly show the exact plan, country and price, say the price is unverified.",
)


def _get(obj: Any, name: str, default: Any = None) -> Any:
    return obj.get(name, default) if isinstance(obj, dict) else getattr(obj, name, default)


class SearxngSearchTools:
    """Provider-neutral search tools backed by a SearXNG instance."""

    prompt_rules = PROMPT_RULES

    def __init__(
        self,
        base_url: str,
        *,
        timeout_seconds: float = 10.0,
        max_results: int = DEFAULT_MAX_RESULTS,
        opener: Callable[..., Any] = urllib.request.urlopen,
    ):
        if not base_url.startswith(("http://", "https://")):
            raise ValueError("SEARXNG_URL must start with http:// or https://")
        if max_results < 1:
            raise ValueError("max_results must be at least 1")
        self.base_url = base_url.rstrip("/")
        self.timeout_seconds = timeout_seconds
        self.max_results = max_results
        self._open = opener
        self.definitions = [TOOL_DEFINITION]

    def search_url(self, query: str) -> str:
        return f"{self.base_url}/search?" + urllib.parse.urlencode({"q": query, "format": "json"})

    def search(self, query: str) -> str:
        """Run one search and return model-readable text. Failures become an ``Error: ...`` string."""
        query = query.strip()
        if not query:
            return "Error: the search query is empty."
        request = urllib.request.Request(self.search_url(query), headers={"Accept": "application/json", "User-Agent": "fortis-research-agent"})
        try:
            with self._open(request, timeout=self.timeout_seconds) as response:
                payload = json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            if error.code == 403:
                return "Error: web search is unavailable (SearXNG refused JSON; enable `json` under search.formats)."
            return f"Error: web search is unavailable (HTTP {error.code})."
        except (urllib.error.URLError, TimeoutError, OSError):
            return "Error: web search is unavailable (SearXNG did not respond)."
        except (ValueError, UnicodeDecodeError):
            return "Error: web search returned an unreadable response."
        return self.format_results(payload)

    def format_results(self, payload: Any) -> str:
        results = payload.get("results") if isinstance(payload, dict) else None
        blocks = []
        for result in (results or [])[: self.max_results]:
            if not isinstance(result, dict) or not result.get("url"):
                continue
            if not urllib.parse.urlsplit(str(result["url"])).hostname:
                continue  # engine redirect junk such as "http:///go/v1/…": no site to cite
            snippet = " ".join(str(result.get("content") or "").split())[:SNIPPET_CHARS]
            lines = [f"Title: {result.get('title') or 'N/A'}", f"URL: {result['url']}"]
            if result.get("publishedDate"):
                lines.append(f"Published: {result['publishedDate']}")
            lines.append(f"Snippet: {snippet or 'N/A'}")
            blocks.append("\n".join(lines))
        if not blocks and isinstance(payload, dict) and payload.get("unresponsive_engines"):
            # Nothing found BECAUSE every engine refused (CAPTCHA, rate limit, timeout): that is an outage,
            # not "no such page". Saying so makes the price lookup retry later instead of reporting no price.
            return "Error: web search is unavailable (every search engine refused or timed out)."
        return "\n\n---\n\n".join(blocks) or "No search results found."

    def handle_tool_calls(self, message: Any) -> list[dict[str, Any]]:
        """Answer every tool call in an assistant message (unknown tools get an error, never dropped)."""
        replies = []
        for call in _get(message, "tool_calls") or []:
            function = _get(call, "function")
            name = _get(function, "name")
            if name != TOOL_NAME:
                content = f'Error: unknown tool "{name}"'
            else:
                try:
                    args = json.loads(_get(function, "arguments") or "{}")
                except json.JSONDecodeError:
                    args = None
                query = args.get("query") if isinstance(args, dict) else None
                content = self.search(query) if isinstance(query, str) else "Error: web_search needs a string `query`."
            replies.append({"role": "tool", "tool_call_id": _get(call, "id"), "content": content})
        return replies
