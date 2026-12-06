-- Outlook uses the same durable OAuth-state and encrypted-token tables as Gmail. The nonce binds
-- the Microsoft ID token to this one-time authorization request.
ALTER TABLE oauth_states
    ADD COLUMN oidc_nonce TEXT;

ALTER TABLE connections
    ADD COLUMN provider_account_label TEXT;

UPDATE connections
   SET provider_account_label = provider_account_id
 WHERE provider = 'GMAIL';

ALTER TABLE oauth_states
    DROP CONSTRAINT oauth_states_provider_valid,
    ADD CONSTRAINT oauth_states_provider_valid CHECK (provider IN ('GMAIL', 'OUTLOOK')),
    ADD CONSTRAINT oauth_states_outlook_nonce_required CHECK (provider <> 'OUTLOOK' OR oidc_nonce IS NOT NULL);

-- Mailbox permissions are independent: Gmail consent must not grant Outlook access (or vice versa).
DROP INDEX consents_one_active_idx;
CREATE UNIQUE INDEX consents_one_active_idx
    ON consents (user_id, source_type, purpose, (COALESCE(scope_json->>'provider', '')))
    WHERE revoked_at IS NULL;
