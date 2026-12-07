-- Official price checks by the Research Agent (ARCHITECTURE.md §3.2, §8.1; ADR 0007).
--
-- A lookup is one run of POST /v1/research/lookup for a provider in a billing country. Prices are
-- public facts, not user data: lookups and findings have no owner and are shared by every user who
-- has that provider. requested_by only lets the backend rate-limit requests; it is cleared when the
-- user is erased.
CREATE TABLE research_lookups (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    provider TEXT NOT NULL,          -- normalized key, e.g. netflix, spotify (matches research_findings.provider)
    provider_name TEXT NOT NULL,     -- as sent to the AI service, e.g. Spotify
    country CHAR(2) NOT NULL,
    status TEXT NOT NULL DEFAULT 'QUEUED',
    requested_by UUID,
    requested_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    findings_count INTEGER NOT NULL DEFAULT 0,
    verified_count INTEGER NOT NULL DEFAULT 0,
    domains_version TEXT,            -- the official-domain list the AI service used (a draft until approved)
    error_code TEXT,                 -- a safe code (AI_HTTP_503, …), never provider text

    CONSTRAINT research_lookups_requester_fk
        FOREIGN KEY (requested_by) REFERENCES users(id) ON DELETE SET NULL,
    CONSTRAINT research_lookups_country_format CHECK (country ~ '^[A-Z]{2}$'),
    CONSTRAINT research_lookups_provider_format CHECK (provider ~ '^[a-z0-9]{1,60}$'),
    CONSTRAINT research_lookups_status_valid CHECK (
        status IN ('QUEUED', 'COMPLETED', 'NO_FINDINGS', 'NOT_SUPPORTED', 'FAILED')
    ),
    CONSTRAINT research_lookups_done_has_time CHECK (status = 'QUEUED' OR completed_at IS NOT NULL),
    CONSTRAINT research_lookups_counts CHECK (verified_count >= 0 AND findings_count >= verified_count)
);

CREATE INDEX research_lookups_latest_idx ON research_lookups (provider, country, requested_at DESC);
CREATE INDEX research_lookups_requester_idx ON research_lookups (requested_by, requested_at DESC);
-- At most one queued lookup per provider and country: a second request joins the first.
CREATE UNIQUE INDEX research_lookups_one_queued_idx ON research_lookups (provider, country) WHERE status = 'QUEUED';

ALTER TABLE research_findings
    ADD COLUMN lookup_id UUID,
    ADD CONSTRAINT findings_lookup_fk FOREIGN KEY (lookup_id) REFERENCES research_lookups(id) ON DELETE CASCADE;
CREATE INDEX findings_by_lookup_idx ON research_findings (lookup_id);
