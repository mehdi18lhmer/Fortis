-- Talking to Fori through a Vapi voice call (ADR 0010).
--
-- 1. A new consent source: VOICE. During a call the user's voice goes to Vapi and its speech
--    providers (Deepgram, ElevenLabs), so the user agrees to that first (ARCHITECTURE.md §13, §19.1).
--    The consent row is VOICE + CHAT, scope {"processor": "VAPI"}.
ALTER TABLE consents DROP CONSTRAINT consents_source_valid;
ALTER TABLE consents
    ADD CONSTRAINT consents_source_valid CHECK (
        source_type IN (
            'EMAIL_RECEIPT', 'DOCUMENT_UPLOAD', 'ANDROID_USAGE',
            'PROVIDER_API', 'VOICE', 'CATALOG', 'OTHER'
        )
    );

-- 2. One row per voice call the app starts (POST /v1/voice/calls).
--    Vapi's servers call Fortis during the call without the user's login. The app hands Vapi a random
--    one-call token, and only its SHA-256 hash is stored here. That hash finds the user and the conversation.
--    No audio, no text: only ids, the language and times.
CREATE TABLE voice_calls (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    token_hash BYTEA NOT NULL,
    chat_session_id UUID,          -- the conversation the spoken questions go into; set by the first question if null
    vapi_call_id TEXT,             -- Vapi's call id, tied on the first question; another call id is refused
    language TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    questions INTEGER NOT NULL DEFAULT 0,

    CONSTRAINT voice_calls_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    -- Deleting a conversation ("New chat", retention) must not delete the call: the next question starts a new one.
    -- (user_id, chat_session_id): a call can only point at its own user's conversation.
    CONSTRAINT voice_calls_chat_session_owner_fk FOREIGN KEY (user_id, chat_session_id)
        REFERENCES chat_sessions(user_id, id) ON DELETE SET NULL (chat_session_id),
    CONSTRAINT voice_calls_token_hash_unique UNIQUE (token_hash),
    CONSTRAINT voice_calls_token_hash_length CHECK (octet_length(token_hash) = 32),
    CONSTRAINT voice_calls_language_valid CHECK (language IN ('en', 'fr', 'ar')),
    CONSTRAINT voice_calls_vapi_call_id_format CHECK (vapi_call_id IS NULL OR vapi_call_id ~ '^[A-Za-z0-9_-]{1,100}$'),
    CONSTRAINT voice_calls_expires_after_created CHECK (expires_at > created_at),
    CONSTRAINT voice_calls_questions_non_negative CHECK (questions >= 0)
);

-- The hourly limit counts a user's recent calls; the cleanup job deletes old ones.
CREATE INDEX voice_calls_user_idx ON voice_calls (user_id, created_at DESC);
CREATE INDEX voice_calls_expires_idx ON voice_calls (expires_at);
