-- Usage data

-- Stores daily activity observed on one user's device for one merchant.
-- NULL seconds means usage is unknown; zero means Fortis measured no activity.
CREATE TABLE usage_daily (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    device_id UUID NOT NULL,
    merchant_id UUID NOT NULL,
    day DATE NOT NULL,
    observed_seconds INTEGER, -- NULL is unknown; 0 is measured zero activity.
    coverage TEXT NOT NULL, -- Describes how complete this device/window observation is.
    quality TEXT,
    event_id TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT usage_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT usage_device_owner_fk
        FOREIGN KEY (user_id, device_id)
        REFERENCES devices(user_id, id) ON DELETE CASCADE,
    CONSTRAINT usage_merchant_fk
        FOREIGN KEY (merchant_id) REFERENCES merchants(id),
    CONSTRAINT usage_one_device_merchant_day UNIQUE (
        user_id, device_id, merchant_id, day
    ),
    CONSTRAINT usage_seconds_nonnegative CHECK (
        observed_seconds IS NULL OR observed_seconds >= 0
    ),
    CONSTRAINT usage_coverage_valid CHECK (
        coverage IN (
            'UNKNOWN', 'NONE_CONNECTED', 'PARTIAL',
            'ADEQUATE_FOR_WINDOW', 'STALE', 'REVOKED'
        )
    ),
    CONSTRAINT usage_quality_valid CHECK (
        quality IS NULL OR quality IN ('HIGH', 'MEDIUM', 'LOW', 'UNKNOWN')
    )
);

-- One received event can create at most one row for a user.
CREATE UNIQUE INDEX usage_event_once_idx
    ON usage_daily (user_id, event_id)
    WHERE event_id IS NOT NULL;
CREATE INDEX usage_by_user_day_idx
    ON usage_daily (user_id, day DESC);
CREATE INDEX usage_by_user_merchant_day_idx
    ON usage_daily (user_id, merchant_id, day DESC);

-- Maps a usage identity (an app package or service id seen on a device) to the user's canonical
-- subscription, so usage is counted for the right subscription. mapping_source says who decided:
-- the user, a catalog rule, or a suggestion still waiting for the user (ARCHITECTURE.md §6.1).
CREATE TABLE service_identity_map (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    service_id TEXT NOT NULL, -- e.g. Android package "com.spotify.music"
    subscription_id UUID NOT NULL,
    mapping_source TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT identity_map_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT identity_map_source_valid CHECK (
        mapping_source IN ('USER_CONFIRMED', 'CATALOG_RULE', 'SUGGESTED')
    ),
    CONSTRAINT identity_map_status_valid CHECK (
        status IN ('ACTIVE', 'REJECTED', 'RETIRED')
    )
);

-- A usage identity points to at most one active subscription per user.
CREATE UNIQUE INDEX identity_map_one_active_idx
    ON service_identity_map (user_id, service_id)
    WHERE status = 'ACTIVE';
