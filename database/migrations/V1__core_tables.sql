-- Core identity and ownership

-- Stores Fortis accounts. Other user-owned tables refer to this table by user_id.
CREATE TABLE users (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email TEXT,
    identity_ref TEXT,
    locale TEXT NOT NULL DEFAULT 'en',
    timezone TEXT NOT NULL DEFAULT 'UTC',
    default_currency CHAR(3) NOT NULL DEFAULT 'USD',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    deleted_at TIMESTAMPTZ,

    CONSTRAINT users_has_identity CHECK (
        email IS NOT NULL OR identity_ref IS NOT NULL
    ),
    CONSTRAINT users_email_unique UNIQUE (email),
    CONSTRAINT users_identity_ref_unique UNIQUE (identity_ref),
    CONSTRAINT users_default_currency_format CHECK (
        default_currency ~ '^[A-Z]{3}$'
    )
);

-- Stores user devices. Usage rows use user_id and device_id together to enforce ownership.
CREATE TABLE devices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    platform TEXT NOT NULL,
    public_key TEXT,
    last_seen_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT devices_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT devices_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT devices_platform_valid CHECK (
        platform IN ('ANDROID', 'IOS', 'WEB', 'DESKTOP', 'OTHER')
    )
);

CREATE INDEX devices_active_by_user_idx
    ON devices (user_id, last_seen_at DESC)
    WHERE revoked_at IS NULL;

-- Stores each user's permission grants and revocations by source and purpose.
CREATE TABLE consents (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    source_type TEXT NOT NULL,
    purpose TEXT NOT NULL,
    scope_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    policy_version TEXT NOT NULL,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,

    CONSTRAINT consents_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT consents_source_valid CHECK (
        source_type IN (
            'EMAIL_RECEIPT', 'DOCUMENT_UPLOAD', 'ANDROID_USAGE',
            'PROVIDER_API', 'CATALOG', 'OTHER'
        )
    ),
    CONSTRAINT consents_purpose_valid CHECK (
        purpose IN (
            'DISCOVERY', 'USAGE_MONITORING', 'CLASSIFICATION',
            'RECOMMENDATIONS', 'NOTIFICATIONS', 'TRAINING', 'OTHER'
        )
    ),
    CONSTRAINT consents_revoked_after_granted CHECK (
        revoked_at IS NULL OR revoked_at >= granted_at
    )
);

CREATE INDEX consents_active_by_user_idx
    ON consents (user_id, source_type, purpose)
    WHERE revoked_at IS NULL;

-- Stores authorized data-source connections. Token values stay in protected secret storage.
CREATE TABLE connections (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    provider TEXT NOT NULL,
    status TEXT NOT NULL,
    scopes JSONB NOT NULL DEFAULT '[]'::JSONB,
    encrypted_token_ref TEXT, -- Reference to encrypted secret storage; never the token itself.
    sync_cursor TEXT,
    last_sync_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,

    CONSTRAINT connections_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT connections_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT connections_status_valid CHECK (
        status IN ('PENDING', 'ACTIVE', 'STALE', 'REVOKED', 'ERROR')
    ),
    CONSTRAINT connections_scopes_array CHECK (
        jsonb_typeof(scopes) = 'array'
    ),
    CONSTRAINT connections_active_not_revoked CHECK (
        status <> 'ACTIVE' OR revoked_at IS NULL
    )
);

CREATE INDEX connections_by_user_status_idx
    ON connections (user_id, status, last_sync_at DESC);

-- Stores canonical merchant names and matching hints used by subscriptions and usage.
CREATE TABLE merchants (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    normalized_name TEXT NOT NULL,
    aliases JSONB NOT NULL DEFAULT '[]'::JSONB,
    known_app_package_ids JSONB NOT NULL DEFAULT '[]'::JSONB,
    category TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT merchants_name_unique UNIQUE (normalized_name),
    CONSTRAINT merchants_aliases_array CHECK (jsonb_typeof(aliases) = 'array'),
    CONSTRAINT merchants_packages_array CHECK (
        jsonb_typeof(known_app_package_ids) = 'array'
    )
);

-- Stores a user's subscription claim and its original price and billing interval.
CREATE TABLE subscriptions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    merchant_id UUID NOT NULL,
    plan TEXT,
    amount NUMERIC(19, 4), -- Original amount, kept at exact decimal precision.
    currency CHAR(3), -- Original ISO 4217 code; do not infer or convert silently.
    billing_cycle TEXT,
    billing_interval_count INTEGER,
    next_renewal DATE, -- Billing date in the user's/source's local calendar.
    state TEXT NOT NULL DEFAULT 'UNKNOWN',
    confidence NUMERIC(5, 4),
    last_verified_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT subscriptions_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT subscriptions_merchant_fk
        FOREIGN KEY (merchant_id) REFERENCES merchants(id),
    CONSTRAINT subscriptions_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT subscriptions_amount_nonnegative CHECK (
        amount IS NULL OR amount >= 0
    ),
    CONSTRAINT subscriptions_currency_format CHECK (
        currency IS NULL OR currency ~ '^[A-Z]{3}$'
    ),
    CONSTRAINT subscriptions_amount_has_currency CHECK (
        (amount IS NULL) = (currency IS NULL)
    ),
    CONSTRAINT subscriptions_billing_cycle_valid CHECK (
        billing_cycle IS NULL OR billing_cycle IN (
            'WEEKLY', 'MONTHLY', 'QUARTERLY', 'SEMIANNUAL',
            'ANNUAL', 'BIENNIAL', 'IRREGULAR', 'UNKNOWN'
        )
    ),
    CONSTRAINT subscriptions_interval_positive CHECK (
        billing_interval_count IS NULL OR billing_interval_count > 0
    ),
    CONSTRAINT subscriptions_state_valid CHECK (
        state IN (
            'UNKNOWN', 'POSSIBLE', 'LIKELY', 'CONFIRMED_BILLING', 'TRIAL',
            'PAYMENT_FAILED', 'PAUSED', 'CANCELLATION_REQUESTED',
            'CANCELLED_CONFIRMED', 'EXPIRED'
        )
    ),
    CONSTRAINT subscriptions_confidence_range CHECK (
        confidence IS NULL OR confidence BETWEEN 0 AND 1
    )
);

CREATE INDEX subscriptions_by_user_state_idx
    ON subscriptions (user_id, state, next_renewal);
CREATE INDEX subscriptions_by_merchant_idx
    ON subscriptions (merchant_id);

-- Stores protected evidence references and provenance, not raw email or document contents.
-- Optional subscription and connection links must belong to the same user.
CREATE TABLE evidence (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID,
    connection_id UUID,
    source_type TEXT NOT NULL,
    external_id_hash TEXT, -- Hashed source event ID used to reject duplicate evidence.
    event_type TEXT NOT NULL,
    captured_at TIMESTAMPTZ NOT NULL,
    document_quality TEXT,
    evidence_ref TEXT NOT NULL, -- Protected object reference, not document contents.
    extraction_version TEXT,
    provenance JSONB NOT NULL DEFAULT '{}'::JSONB,
    retention_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT evidence_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT evidence_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id)
        ON DELETE SET NULL (subscription_id),
    CONSTRAINT evidence_connection_owner_fk
        FOREIGN KEY (user_id, connection_id)
        REFERENCES connections(user_id, id)
        ON DELETE SET NULL (connection_id),
    CONSTRAINT evidence_source_valid CHECK (
        source_type IN (
            'EMAIL_RECEIPT', 'DOCUMENT_UPLOAD', 'PROVIDER_API',
            'USER_REPORT', 'ANDROID_USAGE', 'OTHER'
        )
    ),
    CONSTRAINT evidence_event_valid CHECK (
        event_type IN (
            'RENEWAL_INVOICE', 'TRIAL_NOTICE', 'PRICE_CHANGE',
            'CANCELLATION_NOTICE', 'SUBSCRIPTION_CLAIM', 'USAGE_SUMMARY', 'OTHER'
        )
    ),
    CONSTRAINT evidence_quality_valid CHECK (
        document_quality IS NULL OR document_quality IN ('HIGH', 'MEDIUM', 'LOW', 'UNKNOWN')
    ),
    CONSTRAINT evidence_retention_after_created CHECK (
        retention_until IS NULL OR retention_until >= created_at
    )
);

CREATE UNIQUE INDEX evidence_external_event_unique_idx
    ON evidence (user_id, source_type, external_id_hash)
    WHERE external_id_hash IS NOT NULL;
CREATE INDEX evidence_by_user_time_idx
    ON evidence (user_id, captured_at DESC);
CREATE INDEX evidence_by_subscription_idx
    ON evidence (user_id, subscription_id, captured_at DESC);
