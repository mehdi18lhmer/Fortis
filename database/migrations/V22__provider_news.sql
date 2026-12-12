-- Recent news about the providers users subscribe to (ARCHITECTURE.md §3.2 priority 4, ADR 0018).
-- News is CONTEXT, never a billing fact: no amount column, nothing here is ever compared with a user's price.
-- V19-V21 are reserved by PR #438; see ADR 0018 for the merge order.

CREATE TABLE news_checks (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider TEXT NOT NULL,          -- normalized key, the same as research_lookups.provider (netflix, spotify)
    provider_name TEXT NOT NULL,     -- as sent to the AI service, e.g. Spotify
    country CHAR(2) NOT NULL,
    status TEXT NOT NULL DEFAULT 'QUEUED',
    requested_by UUID,               -- NULL for the daily watch
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    item_count INTEGER NOT NULL DEFAULT 0,
    sources_version TEXT,            -- the news-site allowlist the AI service used (a draft until approved)
    error_code TEXT,                 -- a safe code (AI_HTTP_503, ...), never provider text

    CONSTRAINT news_checks_requester_fk FOREIGN KEY (requested_by) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT news_checks_country_format CHECK (country ~ '^[A-Z]{2}$'),
    CONSTRAINT news_checks_provider_format CHECK (provider ~ '^[a-z0-9]{1,60}$'),
    CONSTRAINT news_checks_status_valid CHECK (status IN ('QUEUED', 'COMPLETED', 'NO_FINDINGS', 'FAILED')),
    CONSTRAINT news_checks_done_has_time CHECK (status = 'QUEUED' OR completed_at IS NOT NULL),
    CONSTRAINT news_checks_count CHECK (item_count >= 0)
);

CREATE INDEX news_checks_latest_idx ON news_checks (provider, country, requested_at DESC);
CREATE INDEX news_checks_requester_idx ON news_checks (requested_by, requested_at DESC);
-- At most one queued check per provider and country: a second request joins the first.
CREATE UNIQUE INDEX news_checks_one_queued_idx ON news_checks (provider, country) WHERE status = 'QUEUED';

CREATE TABLE news_items (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    check_id UUID NOT NULL,
    provider TEXT NOT NULL,
    country CHAR(2) NOT NULL,
    title TEXT NOT NULL,             -- the search result's own title, never the model's wording
    url TEXT NOT NULL,
    source_domain TEXT NOT NULL,
    official BOOLEAN NOT NULL,       -- on the provider's own domains (its newsroom), else an allowlisted news site
    published_on DATE NOT NULL,      -- from the search result, never from the model
    topic TEXT NOT NULL,
    quote TEXT NOT NULL,             -- a short sentence copied from the result
    retrieved_at TIMESTAMPTZ NOT NULL,

    CONSTRAINT news_items_check_fk FOREIGN KEY (check_id) REFERENCES news_checks(id) ON DELETE CASCADE,
    CONSTRAINT news_items_provider_format CHECK (provider ~ '^[a-z0-9]{1,60}$'),
    CONSTRAINT news_items_country_format CHECK (country ~ '^[A-Z]{2}$'),
    CONSTRAINT news_items_title_length CHECK (char_length(title) BETWEEN 1 AND 300),
    CONSTRAINT news_items_url_https CHECK (url ~ '^https://' AND char_length(url) <= 2000),
    CONSTRAINT news_items_domain_length CHECK (char_length(source_domain) BETWEEN 1 AND 253),
    CONSTRAINT news_items_quote_length CHECK (char_length(quote) BETWEEN 1 AND 300),
    CONSTRAINT news_items_topic_valid CHECK (
        topic IN ('PRICE', 'PLANS', 'FEATURES', 'ACCOUNT_SHARING', 'AVAILABILITY', 'OUTAGE_OR_SECURITY', 'OTHER')
    ),
    CONSTRAINT news_items_one_per_check UNIQUE (check_id, url)
);

CREATE INDEX news_items_provider_idx ON news_items (provider, country, published_on DESC);

-- The orchestrator runs news checks as their own workflow.
ALTER TABLE workflow_runs DROP CONSTRAINT workflow_runs_workflow_valid;
ALTER TABLE workflow_runs ADD CONSTRAINT workflow_runs_workflow_valid
    CHECK (workflow IN ('RECEIPT', 'ANALYSIS', 'PRICE_CHECK', 'GMAIL_SCAN', 'NEWS_CHECK'));
