-- Gmail connection (ARCHITECTURE.md §3.1, §11.1, ADR 0006).
--
-- connections keeps OAuth METADATA only; its encrypted_token_ref points to a row here. The refresh
-- token itself is stored encrypted with AES-256-GCM by the backend (key FORTIS_TOKEN_ENCRYPTION_KEY,
-- never in the database), so a database dump alone never reveals a Google token.
CREATE TABLE connection_secrets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    key_version TEXT NOT NULL,
    nonce BYTEA NOT NULL,
    ciphertext BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT connection_secrets_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT connection_secrets_nonce_size CHECK (octet_length(nonce) = 12),
    CONSTRAINT connection_secrets_ciphertext_size CHECK (octet_length(ciphertext) BETWEEN 17 AND 8192)
);

CREATE INDEX connection_secrets_user_idx ON connection_secrets (user_id);

-- One pending Google sign-in: single use, expires after a few minutes. Only the SHA-256 of the
-- state is stored (the state travels through the browser); the PKCE verifier never leaves the backend.
CREATE TABLE oauth_states (
    state_sha256 TEXT PRIMARY KEY,
    user_id UUID NOT NULL,
    provider TEXT NOT NULL,
    code_verifier TEXT NOT NULL,
    return_uri TEXT NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT oauth_states_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT oauth_states_sha256_format CHECK (state_sha256 ~ '^[0-9a-f]{64}$'),
    CONSTRAINT oauth_states_provider_valid CHECK (provider IN ('GMAIL')),
    CONSTRAINT oauth_states_expiry_after_created CHECK (expires_at > created_at)
);

CREATE INDEX oauth_states_expiry_idx ON oauth_states (expires_at);

-- At most one live connection per user and provider (reconnecting revokes the old one first).
CREATE UNIQUE INDEX connections_one_live_per_provider
    ON connections (user_id, provider) WHERE revoked_at IS NULL;

-- Which receipt (evidence row) an email became, so the Discovery result can be written back to
-- the message ref (outcome) and the same email is never sent twice.
ALTER TABLE email_message_refs
    ADD COLUMN evidence_id UUID,
    ADD CONSTRAINT message_refs_evidence_owner_fk
        FOREIGN KEY (user_id, evidence_id) REFERENCES evidence(user_id, id) ON DELETE SET NULL (evidence_id);
