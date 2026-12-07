# ADR 0007 — Official price check: Research Agent lookup, deterministic verification, shared 7-day cache

**Status:** Proposed (built on 2026-12-04; awaiting the project owner's review).

**Date:** 2026-12-04

## Context

- ARCHITECTURE.md §3.2: the Research Agent may plan searches, but **model memory is never proof of a current price**; retrieval adapters fetch the pages. §3.5 lists `research_plan_options` as a chatbot tool. §20 left the official-domain allowlist open and asked validators to check the source domain before a finding is stored.
- ADR 0005 gives us SearXNG (default) or Exa. Live tests showed search results mixing official pages with blogs, Instagram posts and resellers, and snippets that are cut off or out of date.
- Groq's free tier allows a limited number of tokens per day (200k for `gpt-oss-120b` on this account); one lookup costs roughly 10–20k.

## Decision

1. **Three steps, only the first two use the LLM** (`ai/service/fortis_ai/agents/price_lookup.py`, `POST /v1/research/lookup`):
   1. *Search*: the Research Agent loop plans up to a few web searches. Then **our code** (not the model) reads up to 3 official pages found by the search (`tools/page_fetch.py`: HTTPS only, allowlisted hosts only, redirects must stay on the list, 1.5 MB, 10 s, HTML/text only). Only the price lines of a page (with the two lines above each, where plan names are) are passed on, to keep the token cost down.
   2. *Extract*: one strict-JSON call lists `{plan, amount, currency, billing_cycle, tax_treatment, source_url, quote}` from that evidence only.
   3. *Check* (deterministic): the URL must be one the search returned (retyped dashes are mapped back); the quote must be in the result or page **of that URL**; amount and currency must be in the quote; the plan name in the quote or in that result's title/text; tax treatment is kept only if the quote has tax wording. Anything else is dropped with a reason code (`URL_NOT_FROM_SEARCH`, `QUOTE_NOT_IN_RESULTS`, `NOT_IN_QUOTE`, `BAD_AMOUNT`, …).
2. **Official vs verified.** *Official* = the URL's host is on the provider's entry in `OFFICIAL_DOMAINS` (DRAFT list `official-domains-v1-draft`, 21 providers; the team must approve it). *Verified* = official **and** our code fetched that page and found the amount, currency and plan in it. The app and the chatbot show **verified prices only**; other findings are stored as `PENDING_VERIFICATION` and only counted ("N other prices were seen elsewhere and aren't shown").
3. **Unsupported provider** → `PROVIDER_NOT_SUPPORTED` without any LLM call or search.
4. **Privacy.** Only the provider name and the country are sent to the AI service and the search engine. The user's plan, price and identity never leave the backend; the comparison with the user's own price is done in Java (`PriceComparison`).
5. **Global, shared cache.** Prices are public facts: `research_lookups` / `research_findings` are not user-owned (`requested_by` is set NULL on account erasure). An answer with verified prices is current for **7 days** (`fortis.research.freshness`), "no verified price" for **1 day** (`no-findings-freshness`: it can come from a bad search day). "No verified price" covers both nothing found and only prices that could not be confirmed on their page: the user sees nothing from either. A user asking for a provider/country already queued or fresh joins that answer. At most one queued lookup per provider + country (partial unique index).
6. **Asynchronous.** `POST /v1/subscriptions/{id}/price-check` → 202 and outbox event `RESEARCH_LOOKUP_REQUESTED`; `ResearchWorker` calls the AI service (150 s timeout), retries outages 3 times with backoff (`SEARCH_UNAVAILABLE`, `LLM_CALL_FAILED`, `LLM_RATE_LIMITED`, HTTP 5xx) and marks the lookup `FAILED` after that; a 422 fails at once. The app polls `GET …/price-check` every 4 s (up to 3 minutes).
7. **Limits.** 10 new lookups per user per hour (429). Country default `MA` (`fortis.research.country`), until users have a billing country.
8. **Comparison wording.** SAME / YOU_PAY_MORE / YOU_PAY_LESS / NOT_COMPARABLE (other currency or cycle) / NO_MATCHING_PLAN (zero or several plan-name matches) / YOUR_PRICE_UNKNOWN. A difference is **never** attributed to tax or fees: the app says "Fortis doesn't know why".

## Consequences

- A live run (2026-12-04, real Groq + SearXNG) verified Spotify Morocco prices on spotify.com/ma-fr. Netflix gave only Instagram/third-party prices, correctly not shown. Results depend on what the search engines return on the day.
- SearXNG engines block automated use: DuckDuckGo answers a CAPTCHA, Google CSE and Qwant suspend the instance. `infra/searxng/settings.yml` now enables Brave, Bing, Startpage and Mojeek too and waits up to 6–10 s. When every engine refuses, the search tool reports an outage (retry later) instead of "no results".
- Groq's daily token limit allows roughly 10–15 lookups a day on the free tier; the shared cache keeps the real number low. A paid tier or Exa is needed for more.
- The domain list is a draft and must be reviewed; a wrong entry would let a non-official site count as official.
- `research_findings` rows with `claim_json` (quote, official flag, domains version) give each displayed price its source, date and quote for audit.
