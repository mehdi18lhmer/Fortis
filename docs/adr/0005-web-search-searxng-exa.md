# ADR 0005 — Web search for the Research Agent: self-hosted SearXNG (default), Exa (optional)

**Status:** Accepted by the project owner on 2026-11-26.

**Date:** 2026-11-26

## Context

- The Research Agent (ARCHITECTURE.md §3.2, ADR 0004) must retrieve official pricing and tax pages; model memory is never evidence. It needs a web search provider.
- Groq exposes an OpenAI-compatible Chat Completions API, so search is offered to the model as an OpenAI-format function tool.
- Two options were tried live on 2026-11-26 with "Netflix plans prices Morocco":
  - **Exa** (paid API): 10 results, all third-party sites (news, price blogs); none from netflix.com.
  - **SearXNG** (open source, self-hosted, free): results included `netflix.com/ma-en` and `help.netflix.com`, and `site:help.netflix.com` restricted results to the official help center.

## Decision

1. **Default provider: SearXNG**, self-hosted by Fortis (`infra/docker/docker-compose.yml`, `infra/searxng/settings.yml`).
   - JSON API on (`search.formats: [html, json]`), bot limiter off (only our backend calls it).
   - Bound to `127.0.0.1` because SearXNG has no authentication. If it ever runs on a shared host, put it behind a private network or a reverse proxy with auth.
   - Image pinned by digest; secret key from `SEARXNG_SECRET` in `.env`.
   - Tool: `web_search(query)`; the agent uses `site:<official domain>` to target a provider's own site. Results are title, URL and a short snippet (no full page contents).
2. **Optional provider: Exa** (`SEARCH_PROVIDER=exa`, needs `EXA_API_KEY`), through the `exa-py` OpenAI tool helpers: `web_search(query, objective)` with a required `objective`, plus `get_contents(urls)`. Only Zero-Data-Retention endpoints (`/search`, `/contents`).
3. Every provider exposes the same interface (`definitions`, `prompt_rules`, `handle_tool_calls`), so the Research Agent does not change when the provider changes.
4. The Research Agent's system prompt includes: *"Call web_search before answering unless you're certain the answer can't have changed since your training cutoff."*
5. Keys and URLs are server-side only (repository-root `.env` locally, a secret manager in deployment). Python clients are in the optional `agents` extra; the SearXNG tool uses the standard library only.

## Consequences

- No per-search cost and no third-party API account for the default path; Fortis must run and update the SearXNG container.
- SearXNG forwards queries to public search engines (Google, Bing, DuckDuckGo, …). They can rate-limit or block it, and their terms apply; results quality depends on them. Queries must never contain user personal data — only provider, plan and country.
- Snippets are not full pages: a price seen only in a snippet is **unverified** until a page fetch (later, through allowlisted domains) or a receipt confirms it.
- The official-domain allowlist per provider is still an open team decision (ARCHITECTURE.md §20); validators (M7) must check the source domain before a finding is stored.
