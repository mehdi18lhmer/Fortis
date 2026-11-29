-- Service catalog, research findings and user notifications

-- Stores reviewed services that Fortis may suggest to users.
CREATE TABLE service_catalog (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID,
    category TEXT NOT NULL,
    supported_regions JSONB NOT NULL DEFAULT '[]'::JSONB,
    descriptions JSONB NOT NULL DEFAULT '{}'::JSONB,
    source TEXT NOT NULL,
    verified_at TIMESTAMPTZ NOT NULL, -- When this catalog entry was last checked.
    availability_status TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT catalog_merchant_fk
        FOREIGN KEY (merchant_id) REFERENCES merchants(id),
    CONSTRAINT catalog_regions_array CHECK (
        jsonb_typeof(supported_regions) = 'array'
    ),
    CONSTRAINT catalog_descriptions_object CHECK (
        jsonb_typeof(descriptions) = 'object'
    ),
    CONSTRAINT catalog_availability_valid CHECK (
        availability_status IN ('AVAILABLE', 'LIMITED', 'UNAVAILABLE', 'UNKNOWN')
    )
);

CREATE INDEX catalog_by_category_idx
    ON service_catalog (category, availability_status, verified_at DESC);

-- Stores what the Research Agent found about a provider's plan: price, tax or fee terms,
-- or an alternative (ARCHITECTURE.md §3.2, §6.2; replaces the earlier service_prices table).
-- Every fact keeps its source URL, country, retrieval time and verification state. A finding is
-- a PUBLIC claim; it never overwrites what the user actually paid (subscription_charges).
-- Model memory is never a source: source_url is required.
CREATE TABLE research_findings (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    service_id UUID, -- optional link to the curated catalog entry
    merchant_id UUID,
    provider TEXT NOT NULL, -- normalized provider name, e.g. netflix
    plan TEXT, -- NULL when the claim is not about one plan (e.g. a tax rule)
    country CHAR(2) NOT NULL, -- ISO 3166-1 alpha-2 billing country, e.g. MA
    claim_type TEXT NOT NULL,
    claimed_amount NUMERIC(19, 4), -- for PLAN_PRICE claims
    currency CHAR(3),
    billing_cycle TEXT,
    tax_treatment TEXT NOT NULL DEFAULT 'UNKNOWN',
    claim_json JSONB NOT NULL DEFAULT '{}'::JSONB, -- extra structured detail of the claim
    source_url TEXT NOT NULL,
    source_domain TEXT NOT NULL, -- checked against the official-domain allowlist (§20)
    source_kind TEXT NOT NULL,
    retrieved_at TIMESTAMPTZ NOT NULL,
    verified_at TIMESTAMPTZ,
    expires_at TIMESTAMPTZ NOT NULL, -- after this the finding is stale and not shown as current
    status TEXT NOT NULL DEFAULT 'PENDING_VERIFICATION',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT findings_service_fk
        FOREIGN KEY (service_id) REFERENCES service_catalog(id) ON DELETE SET NULL,
    CONSTRAINT findings_merchant_fk
        FOREIGN KEY (merchant_id) REFERENCES merchants(id),
    CONSTRAINT findings_country_format CHECK (country ~ '^[A-Z]{2}$'),
    CONSTRAINT findings_claim_type_valid CHECK (
        claim_type IN ('PLAN_PRICE', 'TAX_TERMS', 'FEE_TERMS', 'ALTERNATIVE_PLAN', 'COMMUNITY_CONTEXT')
    ),
    CONSTRAINT findings_price_has_amount CHECK (
        claim_type <> 'PLAN_PRICE'
        OR (claimed_amount IS NOT NULL AND currency IS NOT NULL AND billing_cycle IS NOT NULL)
    ),
    CONSTRAINT findings_amount_nonnegative CHECK (claimed_amount IS NULL OR claimed_amount >= 0),
    CONSTRAINT findings_amount_has_currency CHECK ((claimed_amount IS NULL) = (currency IS NULL)),
    CONSTRAINT findings_currency_format CHECK (currency IS NULL OR currency ~ '^[A-Z]{3}$'),
    CONSTRAINT findings_cycle_valid CHECK (
        billing_cycle IS NULL OR billing_cycle IN (
            'WEEKLY', 'MONTHLY', 'QUARTERLY', 'SEMIANNUAL',
            'ANNUAL', 'BIENNIAL', 'IRREGULAR', 'UNKNOWN'
        )
    ),
    CONSTRAINT findings_tax_valid CHECK (
        tax_treatment IN ('INCLUDED', 'EXCLUDED', 'NOT_APPLICABLE', 'UNKNOWN')
    ),
    CONSTRAINT findings_source_kind_valid CHECK (
        source_kind IN ('OFFICIAL_PROVIDER', 'OFFICIAL_TAX', 'USER_RECEIPT', 'COMMUNITY', 'OTHER')
    ),
    -- Community posts are context only, never billing facts (§3.2).
    CONSTRAINT findings_community_is_context_only CHECK (
        source_kind <> 'COMMUNITY' OR claim_type = 'COMMUNITY_CONTEXT'
    ),
    CONSTRAINT findings_url_http CHECK (source_url ~ '^https?://'),
    CONSTRAINT findings_claim_object CHECK (jsonb_typeof(claim_json) = 'object'),
    CONSTRAINT findings_status_valid CHECK (
        status IN ('PENDING_VERIFICATION', 'VERIFIED', 'REJECTED', 'STALE')
    ),
    CONSTRAINT findings_verified_has_time CHECK (
        status <> 'VERIFIED' OR verified_at IS NOT NULL
    ),
    CONSTRAINT findings_expires_after_retrieved CHECK (expires_at > retrieved_at)
);

CREATE INDEX findings_lookup_idx
    ON research_findings (provider, plan, country, retrieved_at DESC);
CREATE INDEX findings_current_verified_idx
    ON research_findings (provider, country, expires_at)
    WHERE status = 'VERIFIED';

-- Stores scheduled delivery state and a per-user key that prevents duplicate notices.
CREATE TABLE notifications (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    type TEXT NOT NULL,
    due_at TIMESTAMPTZ NOT NULL,
    sent_at TIMESTAMPTZ,
    dedup_key TEXT NOT NULL,
    delivery_status TEXT NOT NULL DEFAULT 'PENDING',
    payload JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT notifications_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT notifications_type_valid CHECK (
        type IN (
            'RENEWAL', 'TRIAL', 'PRICE_CHANGE', 'CONNECTION_STALE', 'RECOMMENDATION',
            'DISCOVERY_REVIEW', 'POTENTIAL_DUPLICATE', 'INSUFFICIENT_COVERAGE', 'OTHER'
        )
    ),
    CONSTRAINT notifications_status_valid CHECK (
        delivery_status IN ('PENDING', 'SENT', 'FAILED', 'CANCELLED', 'SUPPRESSED')
    ),
    CONSTRAINT notifications_dedup_unique UNIQUE (user_id, dedup_key)
);

CREATE INDEX notifications_pending_due_idx
    ON notifications (due_at)
    WHERE delivery_status = 'PENDING';
CREATE INDEX notifications_by_user_due_idx
    ON notifications (user_id, due_at DESC);
