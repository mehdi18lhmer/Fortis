# ADR 0017 — The billing country's VAT rate, read by the Research Agent on the tax authority's site

**Status:** Proposed (built on 2026-12-07; awaiting the project owner's review).

**Date:** 2026-12-07

## Context

- The user asked for "the TVA of the specific country" next to their subscriptions.
- ARCHITECTURE.md §3.2 lists an official tax source as priority 3, with "Do not guess", and says the model's memory is never proof of local tax rules. §19.11: every tax or price claim needs an official source and a date. §14: a price difference is never attributed to tax.
- `research_findings` already allows `claim_type = 'TAX_TERMS'`, `source_kind = 'OFFICIAL_TAX'`, a NULL plan and a NULL amount (V5). V19–V21 are reserved by teammate PR #438, so a design without a migration is preferred.

## Decision

1. **Same pattern as the official price check (ADR 0007).** `fortis_ai/agents/tax_lookup.py`, behind `POST /v1/research/tax-lookup`, follows the same three steps:
   - Search: the Research Agent loop, limited to the country's tax authority sites.
   - Read: our code reads up to 3 of those pages itself, **PDFs included** (see 7).
   - Extract: one strict-JSON call lists `{rate_percent, rate_kind, applies_to, source_url, quote}`.

   Then deterministic checks decide what is kept:
   - the URL came from the search, and the quote is in that URL's result;
   - the rate, with a percent sign, is in the quote;
   - VAT wording is in the quote or in the 200 characters just before it;
   - 0 < rate ≤ 50.

   A rate kind (`STANDARD`, `REDUCED`, `DIGITAL_SERVICES`) is kept only if that same text says it; otherwise the kind is `OTHER`. A finding is **verified** only when:
   - its host is on the country's entry in the DRAFT `OFFICIAL_TAX_DOMAINS` (`official-tax-domains-v1-draft`); and
   - our own fetch of that page found the rate as a percentage, with VAT wording within 200 characters before it (same sentence).

   Only the country code is sent. The United States has no national VAT and is not listed, so it returns `COUNTRY_NOT_SUPPORTED`.
2. **No new workflow, table or migration.** A VAT check is a research lookup of the reserved provider key `vat`, run as the `RESEARCH_LOOKUP` job of the existing `PRICE_CHECK` workflow. `ResearchWorker` calls the tax endpoint for that key and stores `TAX_TERMS` findings: rate data in `claim_json`, `OFFICIAL_TAX` or `OTHER`. `ResearchService.providerKey` maps any merchant whose name reduces to `vat` to "not supported", so no merchant can read or start the country's VAT check as its own price check.
3. **When it runs (`VatChecks.startIfDue`).** It is started when a user asks for a price check (trigger `USER`) and by the daily price watch (trigger `WATCH`, not counted in the watch's daily cap). Only when due:
   - a verified answer or `NOT_SUPPORTED` stays current for `fortis.research.tax-freshness` (30 days);
   - an answer without a verified rate is retried after a day if a rate was verified before (a bad search day), otherwise after a week.

   The lookup has `requested_by = NULL`, so it never uses up a user's limit.
4. **What is shown is deterministic (`VatChecks.current`).** Only verified, unexpired `OFFICIAL_TAX` rates count:
   - one `DIGITAL_SERVICES` rate wins;
   - otherwise one `STANDARD` rate;
   - two different rates of the same kind show nothing, and an uncertain digital rate is never replaced by the standard one.

   It appears as `countryVat` in the price check view (`{country, ratePercent, rateKind, appliesTo, sourceUrl, sourceDomain, checkedAt, domainsVersion}`) and in the chat tool `research_plan_options`.
5. **VAT is context only.**
   - The app card says "for context only: Fortis does not work out the VAT inside your price".
   - Fori's prompt (`chat-prompt-v9`) forbids:
     - a rate from memory;
     - working out the VAT inside a price;
     - saying whether the user's price includes VAT;
     - calling a difference VAT.
   - A new `VAT` topic guard refuses an answer that:
     - mentions VAT without a `research_plan_options` result that has the `countryVat` field; or
     - gives a percentage, in a sentence with VAT wording, that is not the rate the tool returned.
6. **Free-tier fixes found by the live tests, shared by every Research Agent lookup:**
   - The search loop waits out Groq 429s too, not only the extraction call: up to 3 waits of at most 45 s each, inside the deadline.
   - Search results added to the conversation are capped: 4,000 characters each, 12,000 in total. The full text is still kept as evidence for the checks. An Exa result made one request 12,400 tokens, above the 8,000 a minute limit.
   - A tool call on the last round ("Tool choice is none, but model called a tool", 400) keeps the evidence already found instead of failing the lookup.

7. **Official PDFs are read (approved by the owner on 2026-12-07).** Morocco publishes its VAT rate only in its tax code PDF (Code Général des Impôts, 668 pages, 5.7 MB).
   - Only the VAT lookup asks for PDFs (`fetch_text(..., accept_pdf=True)`); price lookups are unchanged. The host must still be on the country's allowlist, HTTPS only, and redirects must stay on that allowlist.
   - The text is extracted with `pypdf` (pure Python, in the `agents` extra) **in a separate Python process** (`python -I`, PDF on stdin). It stops on its own at its page or time limit, and is killed 5 s after that limit. A PDF from the internet is untrusted parser input: a malformed one can neither hang nor crash the AI service.
   - Caps: 12 MB per file (a cut PDF cannot be parsed, so a bigger one gives nothing), 1,000 pages, 20 s of extraction. The time comes from the lookup's budget and always leaves 30 s (+5 s kill grace) for the extraction model call; with no time left, the PDF is not read. The time is measured after the download.
   - A long document has thousands of percentages, so the excerpt given to the extraction model ranks passages: most VAT wording first, then those that also say which rate it is. Verification still searches the whole text.
8. **Its own time budget.** A VAT lookup gets `RESEARCH_TAX_DEADLINE_SECONDS` (default 200 s, 10–230 s); the backend waits `fortis.research.tax-lookup-timeout` (240 s), below the worker's 5-minute lease. Price lookups keep 120 s / 150 s. In the first live run with PDF reading, search and free-tier waits used most of 120 s and the PDF was skipped for lack of time. It runs at most monthly in the background, so the longer budget costs no user any waiting.

## Live tests (2026-12-07, real Groq free tier + Exa; SearXNG's engines were all blocked that day)

- **Morocco, before PDF reading:** the agent found "Le taux normal de la taxe sur la valeur ajoutée est fixé à 20%" on tax.gov.ma, so the finding was official but **not verified**: the rate is only in the tax code PDF. tax.gov.ma's and finances.gov.ma's HTML pages describe VAT without giving the rate.
- **Morocco, with PDF reading (decision 7):** Fortis read the whole tax code itself: 668 pages, 1.34 M characters, in 8.1 s. **20% standard and 7% reduced, both verified** on tax.gov.ma; the lookup took 80 s.
  - The 120B model's daily budget was used up, so this run used `GROQ_MODEL_RESEARCH=openai/gpt-oss-20b` as a process setting.
  - The source is the tax code's **2022 edition** (the PDF tax.gov.ma links today). The app shows the check date, not the edition's date, so the team should check that tax.gov.ma links the current edition.
- **France:**
  - Rates verified on bofip.impots.gouv.fr: 5.5% reduced, and in another run 2.1%.
  - The 20% standard rate was found in one run but wasn't verified at first. The page wraps short lines, and "TVA … taux normal" sat four lines above "Il est fixé à 20 %". That run led to the 200-character window.
  - Search results vary from run to run.
- The full pipeline (watch → `PRICE_CHECK`/`WATCH` → worker → `TAX_TERMS` findings → view → chat) was run live against the dev backend; see the PR.

## Consequences

- No migration and no new workflow name. The VAT check shows up in the agent activity as a `PRICE_CHECK` about "VAT".
- The tax domain list is a draft for the team to approve, like the providers' list (§20).
- `pypdf` is a new dependency of the `agents` extra. Its parser only ever runs in the separate, time-limited process.
- Never: a rate from model memory, a rate from a non-official site shown as fact, VAT computed inside a user's price, or a difference called VAT.
