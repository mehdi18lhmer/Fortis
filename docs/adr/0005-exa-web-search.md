# ADR 0005 — Exa as the Research Agent's web search tool

**Status:** Accepted by the project owner on 2026-11-26.

**Date:** 2026-11-26

## Context

- The Research Agent (ARCHITECTURE.md §3.2, ADR 0004) must retrieve official pricing and tax pages; model memory is never evidence. It needs a retrieval provider.
- Groq exposes an OpenAI-compatible Chat Completions API, so any provider with OpenAI-format tool helpers plugs in without custom glue.

## Decision

1. Use **Exa** for web retrieval: `/search` (`type="auto"`, `contents.highlights`) and `/contents`, through the `exa-py` OpenAI tool helpers (`exa.openai.web_search()`, `exa.openai.get_contents()`, `exa.openai.handle_tool_calls()`).
2. The model writes `query` **and** `objective` on every search; both are passed to Exa unchanged.
3. The Research Agent's system prompt includes Exa's line: *"Call web_search before answering unless you're certain the answer can't have changed since your training cutoff."*
4. Only Exa's Zero-Data-Retention endpoints are used (`/search`, `/contents`); not Websets or Monitors.
5. `EXA_API_KEY` is server-side only (repository-root `.env` locally, a secret manager in deployment).
6. The clients (`openai`, `exa-py`) are an optional `agents` extra of `ai/service`, so the deterministic analyzers stay dependency-free.

## Consequences

- Exa receives agent-written search queries and public URLs only — never user emails, receipts or identifiers.
- No official-domain allowlist (`includeDomains`) is set yet; the per-provider list is an open team decision (ARCHITECTURE.md §20). A live query for Netflix prices in Morocco returned only third-party pages, so the allowlist and source-domain validation (M7) are required before research results are shown to users.
- Exa is a paid API: searches need budgets and caching (ARCHITECTURE.md §3.2).
