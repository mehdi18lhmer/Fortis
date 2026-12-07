-- Backend-only Android usage intake. Credentials are returned once; only SHA-256 hashes persist.
ALTER TABLE devices ADD COLUMN usage_token_hash BYTEA,
    ADD COLUMN usage_time_zone TEXT,
    ADD COLUMN monitoring_started_on DATE;
ALTER TABLE devices ADD CONSTRAINT device_usage_credentials_complete CHECK (
    (usage_token_hash IS NULL AND usage_time_zone IS NULL AND monitoring_started_on IS NULL)
    OR (usage_token_hash IS NOT NULL AND octet_length(usage_token_hash) = 32 AND usage_time_zone IS NOT NULL AND monitoring_started_on IS NOT NULL)
);
CREATE TABLE device_usage_apps (
    user_id UUID NOT NULL,
    device_id UUID NOT NULL,
    service_id TEXT NOT NULL CHECK (service_id ~ '^[A-Za-z0-9._:-]{1,128}$'),
    subscription_id UUID NOT NULL,
    PRIMARY KEY (user_id, device_id, service_id),
    UNIQUE (user_id, device_id, subscription_id),
    UNIQUE (user_id, device_id, service_id, subscription_id),
    FOREIGN KEY (user_id, device_id) REFERENCES devices(user_id,id) ON DELETE CASCADE,
    FOREIGN KEY (user_id, subscription_id) REFERENCES subscriptions(user_id,id) ON DELETE CASCADE
);
ALTER TABLE usage_daily ADD COLUMN service_id TEXT,
    ADD COLUMN subscription_id UUID,
    ADD COLUMN source TEXT,
    ADD COLUMN time_zone TEXT,
    ADD COLUMN day_coverage TEXT;
ALTER TABLE usage_daily ADD CONSTRAINT usage_selected_app_fk
    FOREIGN KEY (user_id,device_id,service_id,subscription_id)
    REFERENCES device_usage_apps(user_id,device_id,service_id,subscription_id) ON DELETE CASCADE;
ALTER TABLE usage_daily ADD CONSTRAINT usage_android_fields CHECK (
    service_id IS NULL OR (subscription_id IS NOT NULL AND source='ANDROID_USAGE_STATS'
    AND time_zone IS NOT NULL AND day_coverage IN ('FULL_DAY','PARTIAL_DAY')
    AND event_id IS NOT NULL AND observed_seconds IS NOT NULL AND observed_seconds <= 86400)
);
ALTER TABLE usage_daily DROP CONSTRAINT usage_one_device_merchant_day;
CREATE UNIQUE INDEX usage_legacy_merchant_day ON usage_daily(user_id,device_id,merchant_id,day) WHERE service_id IS NULL;
CREATE UNIQUE INDEX usage_app_day ON usage_daily(user_id,device_id,service_id,day) WHERE service_id IS NOT NULL;
CREATE INDEX usage_subscription_day ON usage_daily(user_id,subscription_id,day DESC);
