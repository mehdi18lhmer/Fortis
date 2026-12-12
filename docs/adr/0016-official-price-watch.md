# ADR 0016 — Official price watch: weekly Research Agent re-check, deterministic change detection

**Status:** Proposed (built on 2026-12-07; awaiting the project owner's review).

**Date:** 2026-12-07

## Context

- ARCHITECTURE.md §1 promises an alert on price changes. Until now, Fortis read a provider's official price only when a user tapped "Check official price" (ADR 0007), and it never compared two checks.
- §8.3 covers a change of the user's **own bill** (two verified bills). This ADR covers a change of the provider's **listed** price on its own site. The two are separate facts: a listed price can change long before (or without) the user's bill changing, and the wording must keep them apart (§19.7).
- §19.11: every price claim needs an official source and a date. ADR 0007 already gives each verified price its page, quote and check date.
- Groq's free tier allows roughly 10–15 lookups a day (ADR 0007).

## Decision

1. **The watch is an orchestrated workflow, not a new agent.** `PriceWatchScheduler` runs daily (04:30 UTC, `fortis.research.watch-cron`). For each provider with at least one active subscription, it starts the existing `PRICE_CHECK` workflow with trigger `WATCH` when the last answered check is older than `fortis.research.watch-interval` (7 days). The Research Agent does the lookup exactly as for a user's check. It skips:
   - providers whose name the AI service would refuse;
   - providers with a queued check;
   - providers read within the interval, including `NOT_SUPPORTED` answers, so unsupported providers aren't asked daily.

   One exception to the weekly interval: when a check finds **no verified price** for a provider that **had** verified prices before, the watch retries after `no-findings-freshness` (1 day). That is most likely a bad search day; the live test on 2026-12-07 got one for Netflix. Providers that never had a verified price stay weekly, so they don't use up the daily Groq budget.
2. **Cost cap.** At most `fortis.research.watch-max-per-day` (20) watch lookups a day, longest-unchecked first. A watch lookup has `requested_by = NULL`, so it never uses up a user's own limit of 10 an hour. The workflow run is recorded under the provider's earliest active subscriber, because `workflow_runs.user_id` is required. Only the provider name and the country are sent, as in ADR 0007.
3. **Idempotency.**
   - The database allows one queued lookup per provider and country.
   - The job key is the lookup id (`research-lookup:<id>`), not the date. With a date key, a second check of the same provider on the same day would get the same outbox key: the outbox would drop the job and the lookup would stay `QUEUED` forever. An integration test covers this.
4. **Change detection is deterministic** (`PriceChanges`, no model). It runs after **every** lookup that found verified prices, whether started by the watch or by a user, inside the transaction that stores the lookup. It compares the new check's verified, official prices with earlier checks of the same provider and country. A change is reported only when all of these hold:
   - same plan (plan words as in `PriceComparison`), same currency and same billing cycle;
   - exactly one amount for that plan in each check: two amounts (a promotion, a second page) are not certain, so they are not compared;
   - the same tax treatment, or one side unknown;
   - a different amount.

   Each plan is compared with the newest of the last 5 earlier checks that saw it. So a check that missed a plan (page didn't load) neither hides a later change nor creates one. If that newest earlier check saw two amounts for the plan, the search stops there.
5. **Who is told.**
   - Only users with an active subscription to that provider, whose plan matches the changed plan (`PriceComparison.matchPlan`) in the same currency and billing cycle.
   - One `PRICE_CHANGE` notification per lookup, subscription and plan (dedup key), stored `SUPPRESSED`: in-app only, no push in V1, like overlap notices.
   - The payload keeps the old and new amounts, the source page, both check dates and the lookup id.
   - The text says it is the price on the provider's site and that "your own bill may differ".
6. **Where it shows.**
   - The Alerts inbox shows the stored text.
   - `GET /v1/subscriptions/{id}/price-check` gains `latestChange`: the user's last price-change notice for that subscription, within 90 days. The app shows it on the official price card.
   - Fori's `research_plan_options` returns it as `latestOfficialPriceChange`. Prompt `chat-prompt-v8` asks Fori to give both prices, the source and both dates, and to say that the next bill shows whether the change applies to the user.
   - A `PRICE_CHANGE` topic guard refuses an answer that claims a price change without that tool result.

7. **Groq's per-minute limit.** On the free tier, one Netflix lookup used about 6,700 of the 120B model's 8,000 tokens a minute for its search step. Its price-reading call then got 429 "try again in 29 s", and all 3 backend attempts failed the same way.
   - The price-reading call now waits the time Groq asks once, then retries. It waits at most 45 s, and only when the call still fits in the lookup's 120 s budget.
   - A second 429 is still reported as `LLM_RATE_LIMITED`, and the backend retries later. Groq's **daily** limit ("per day", or a wait longer than 45 s) is reported as HTTP 429 `LLM_DAILY_LIMIT` with `Retry-After`. The worker then waits that long, kept within 5 min–6 h, instead of retrying within minutes. The wait does not count as a failed attempt; the job gives up only after 24 hours (ADR 0018, decision 8).

## Live test (2026-12-07, real Groq + SearXNG, dev database)

The earlier Netflix price stored on Dec 6 was set to 65 MAD and moved 8 days back. This was test data, restored afterwards, and the resulting notice was deleted.

- The scheduler started the `PRICE_CHECK` run (trigger `WATCH`) by itself.
- The first check found no verified price. The next-day rule retried it, and the Research Agent read Standard 80 MAD on help.netflix.com. The first attempt of that check hit the per-minute limit during the search step; the backend's retry succeeded.
- One `PRICE_CHANGE` notice reached the dev user (Netflix Standard), and nobody else.
- The Alerts inbox and the subscription's official price card showed the change.
- Fori answered in English and French with both prices and the source.
- For Spotify (no change, and no verified price for the user's plan), Fori said Fortis has no verified official price for that plan.

## Consequences

- Fori questions that read price checks use about 7,000 of the chat model's 8,000 tokens a minute on the free tier. Two such questions within a minute give the fallback answer. A paid Groq tier removes this.

- The first change can be reported at the earliest one interval after a provider's first verified check.
- With many watched providers, the daily cap means some providers are re-read less often than weekly. The cap and the interval are settings, and a paid Groq tier or Exa raises the practical limit.
- A provider page that shows a temporary promotion as the only price can look like a change twice (down, then up again). This is still a verified official price at each check, and the notice says so.
- Provider names are matched to subscriptions with a lower-case, letters-and-digits key in SQL. A merchant name with accents may not be matched until names are normalized.
- The domain list behind "official" is still the draft from ADR 0007. A wrong entry there would also produce wrong change notices.
