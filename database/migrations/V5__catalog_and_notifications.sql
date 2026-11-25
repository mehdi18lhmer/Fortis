-- Service discovery and user notifications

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

-- Stores source-verified prices while preserving each plan's currency and billing cycle.
CREATE TABLE service_prices (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    service_id UUID NOT NULL,
    plan_id TEXT NOT NULL,
    amount NUMERIC(19, 4) NOT NULL,
    currency CHAR(3) NOT NULL,
    billing_cycle TEXT NOT NULL,
    billing_interval_count INTEGER,
    region TEXT NOT NULL,
    source_ref TEXT NOT NULL,
    verified_at TIMESTAMPTZ NOT NULL, -- When this source price was last checked.
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT service_prices_service_fk
        FOREIGN KEY (service_id) REFERENCES service_catalog(id) ON DELETE CASCADE,
    CONSTRAINT service_prices_amount_nonnegative CHECK (amount >= 0),
    CONSTRAINT service_prices_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
    CONSTRAINT service_prices_cycle_valid CHECK (
        billing_cycle IN (
            'WEEKLY', 'MONTHLY', 'QUARTERLY', 'SEMIANNUAL',
            'ANNUAL', 'BIENNIAL', 'IRREGULAR', 'UNKNOWN'
        )
    ),
    CONSTRAINT service_prices_interval_positive CHECK (
        billing_interval_count IS NULL OR billing_interval_count > 0
    ),
    CONSTRAINT service_prices_same_verified_price UNIQUE NULLS NOT DISTINCT (
        service_id, plan_id, region, currency, billing_cycle,
        billing_interval_count, verified_at
    )
);

CREATE INDEX service_prices_by_service_region_idx
    ON service_prices (service_id, region, verified_at DESC);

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
        type IN ('RENEWAL', 'TRIAL', 'PRICE_CHANGE', 'CONNECTION_STALE', 'RECOMMENDATION', 'OTHER')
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
