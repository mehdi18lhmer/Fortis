-- A subscription may cover several explicitly selected apps on the same device.
-- Keep app identity uniqueness and the composite ownership foreign keys from V15.
ALTER TABLE device_usage_apps
    DROP CONSTRAINT device_usage_apps_user_id_device_id_subscription_id_key;
