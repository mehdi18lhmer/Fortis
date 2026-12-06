-- User-facing reminder delivery and receipt forwarding.

ALTER TABLE notifications
    ADD COLUMN read_at TIMESTAMPTZ;

CREATE INDEX notifications_unread_by_user_idx
    ON notifications (user_id, due_at DESC)
    WHERE read_at IS NULL;

CREATE TABLE notification_push_tokens (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    platform TEXT NOT NULL,
    expo_push_token TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,

    CONSTRAINT notification_push_tokens_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT notification_push_tokens_platform_valid
        CHECK (platform IN ('IOS', 'ANDROID')),
    CONSTRAINT notification_push_tokens_token_unique UNIQUE (expo_push_token)
);

CREATE INDEX notification_push_tokens_by_user_idx
    ON notification_push_tokens (user_id)
    WHERE revoked_at IS NULL;

CREATE TABLE user_reminder_preferences (
    user_id UUID PRIMARY KEY,
    renewal_lead_days SMALLINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT reminder_preferences_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT reminder_preferences_lead_days_valid
        CHECK (renewal_lead_days IN (1, 3, 7))
);

CREATE TABLE receipt_forwarding_addresses (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    alias TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    revoked_at TIMESTAMPTZ,

    CONSTRAINT receipt_forwarding_addresses_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT receipt_forwarding_alias_unique UNIQUE (alias),
    CONSTRAINT receipt_forwarding_alias_format CHECK (alias ~ '^[a-f0-9]{48}$')
);

CREATE UNIQUE INDEX receipt_forwarding_one_active_per_user_idx
    ON receipt_forwarding_addresses (user_id)
    WHERE revoked_at IS NULL;

ALTER TABLE consents
    DROP CONSTRAINT consents_source_valid,
    ADD CONSTRAINT consents_source_valid CHECK (
        source_type IN (
            'EMAIL_RECEIPT', 'DOCUMENT_UPLOAD', 'ANDROID_USAGE',
            'PROVIDER_API', 'VOICE', 'CATALOG', 'OTHER', 'PUSH_NOTIFICATION'
        )
    );

ALTER TABLE evidence
    DROP CONSTRAINT evidence_source_valid,
    ADD CONSTRAINT evidence_source_valid CHECK (
        source_type IN (
            'EMAIL_RECEIPT', 'EMAIL_FORWARDING', 'DOCUMENT_UPLOAD', 'PASTED_TEXT', 'PROVIDER_API',
            'USER_REPORT', 'ANDROID_USAGE', 'OTHER'
        )
    );
