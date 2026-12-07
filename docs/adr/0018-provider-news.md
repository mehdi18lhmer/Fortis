# ADR 0018 — Recent news about the providers a user subscribes to

**Status:** Proposed (built on 2026-12-07; awaiting the project owner's review).

**Date:** 2026-12-07

## Context

- The user asked for "news … for the subscriptions", done by the agents and run by the orchestrator.
- ARCHITECTURE.md §3.2 puts this at priority 4: "sourced experiences, complaints, alternatives; **never** authoritative billing facts". §19.11: a claim needs its source and date. Model memory is never proof.
- The Research Agent already searches the web for official prices (ADR 0007) and VAT (ADR 0017). Search results from Exa and SearXNG carry the publisher's date on a `Published:` line.
- News cannot share `research_lookups` with price checks: the latest-answer and one-queued-per-provider rules would mix the two.
- V19–V21 are reserved by teammate PR #438.

## Decision

1. **AI service: `fortis_ai/agents/news_lookup.py` behind `POST /v1/research/news`.** Only `{provider, country}` goes in. Two steps:
   - The Research Agent loop searches the provider's own domains (ADR 0007's list) and a DRAFT allowlist of 33 established news sites, `NEWS_DOMAINS` (`news-sources-v1-draft`): international, tech, French and Moroccan outlets. The search results are enough, so pages are not read.
   - One strict-JSON call then lists the articles `{url, topic, quote}`.
2. **Deterministic checks decide what is kept.** An article is kept only if:
   - its URL came from the search (HTTPS), on the provider's domains or the allowlist;
   - its quote is word for word in a result of that URL;
   - every word of the provider's name is in the title or quote;
   - a result of that URL has a `Published:` date, exactly one date, at most 90 days old and not in the future.

   The title and the date are the search provider's, never the model's wording. Duplicates are dropped, and at most 5 articles are kept, newest first. Topics: `PRICE`, `PLANS`, `FEATURES`, `ACCOUNT_SHARING`, `AVAILABILITY`, `OUTAGE_OR_SECURITY`, `OTHER`.
3. **Backend: its own tables and workflow (migration V22).**
   - `news_checks`: one run per provider and country, global like a price check, one queued at a time.
   - `news_items`: title, URL, site, official flag, publication date, topic and quote. There is **no amount column**.
   - The orchestrator gets a new workflow, `NEWS_CHECK`: job `NEWS_LOOKUP`, outbox event `NEWS_CHECK_REQUESTED`. `NewsWorker` runs it with the price worker's retry rules, checks the shape again, and audits the Research Agent run in `agent_runs` (`input_ref news_checks:<id>`).
4. **When it runs.**
   - **A user asks** on the subscription screen (`POST /v1/subscriptions/{id}/news`):
     - a queued check, or one answered within 3 days, is reused;
     - otherwise a new check starts, with at most 5 new checks per user per hour.
   - **The daily news watch** (05:00 UTC) starts a check for each subscribed provider whose news is more than 7 days old:
     - at most 5 a day, longest-unchecked first;
     - with `requested_by = NULL`, so it never uses up a user's limit.

     The same run deletes checks finished more than 180 days ago, with their articles.
5. **What is shown.** The provider's articles published in the last 90 days, from every check, are shown newest first, with their site and date, and each one opens the article. A failed check never hides articles already found. Fori's `get_subscription_news` returns the same data.
6. **News is context only.**
   - The app says "news isn't an official price and doesn't change your bill".
   - Fori's prompt (`chat-prompt-v10`) says: give the site and date, say only what the quote says, never call it official, never take a price from it, never tell the user to cancel because of it.
   - The new `NEWS` topic guard refuses an answer that talks about news without the tool. It covers "news", "headlines", "actualités", "أخبار", and "reports/announced that". "Good news" is a figure of speech and is not caught.
   - The price-change guard accepts price-change wording when the tool returned a `PRICE` article.
   - An amount in an article's quote never grounds an amount in Fori's answer: quotes are not money fields.
7. **No notification in V1.** News is shown where the user looks for it; a push for every article would be noise. Official price changes keep their own notice (ADR 0016).
8. **Groq's daily limit makes every research worker wait, not retry (found in the live test).** When the free tier's 200k tokens a day were used up, the worker retried after 1 and 2 minutes. Each retry spent tokens on its first calls, so it pushed the day's refill further away. This holds for price, VAT and news.
   - The AI service now answers HTTP **429 `LLM_DAILY_LIMIT`** with `Retry-After` (Groq's own wait) when Groq says "per day", or asks for a wait longer than a lookup can sit out.
   - `AiServiceHttp` keeps that header, and `ResearchWorker` / `NewsWorker` schedule the next attempt no sooner than it, kept within 5 min–6 h (30 min without a header).
   - **A quota wait is not a failed attempt** (`JdbcOutbox.postpone`). The first version counted each wait as one of the 3 attempts, and the second live test showed the result: the check was marked `FAILED` after about 25 minutes (20:26, 20:33, 20:49 UTC) although nothing was wrong with it. Now the check stays queued and runs by itself when the budget is back.
   - It is bounded by age instead of attempts: a job still waiting **24 hours** after it was created is given up (`FAILED`, error `AI_HTTP_429`), so nothing waits forever. Other failures keep the normal backoff and the 3-attempt limit.
   - While a news check waits like this, `GET /v1/subscriptions/{id}/news` answers `WAITING`, not `CHECKING`. The app says the search is queued until the AI's daily limit resets and stops polling, instead of "this can take a minute" for hours. Fori's tool note says the same. (The price and VAT cards still show "checking" in that case; a follow-up.)

## Consequences

- **Migration V22.** PR #438 holds V19–V21: merge #438 before this PR, or renumber, so Flyway never sees V19–V21 after V22 on a shared database (see `docs/adr/migration-v16-v17-rollout.md` for how a collision was handled before).
- The news-site allowlist is a draft for the team to approve (§20), like the providers' list.
- On Groq's free tier a news check costs about as much as a price check. The watch's 5 a day share the daily token budget with the price watch.
- Never: news from model memory, an article from an unlisted site, a date or title written by the model, a price from an article shown as official, or news used as a reason to cancel.

## Live tests (2026-12-07, real Groq free tier + Exa)

- **First run (Netflix, `gpt-oss-20b`; the 120B model's daily budget was used up):** 4 searches, 61 s, no article kept; all four were dropped as `NO_DATE`. The agent had also opened the pages with `get_contents`, whose blocks say `Published: N/A`, and the check read the date only from the block holding the quote. Fixed: the date and title now come from any result of that URL (one date only). The question also says the results are enough, so the agent does not need to open pages.
- Exa's results for "Netflix news" carry dates (e.g. Reuters, CNBC, The Verge, 2026-03-26). Those are older than 90 days, so they are correctly not shown.
