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
