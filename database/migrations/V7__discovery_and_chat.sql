-- Email discovery and chatbot (ARCHITECTURE.md §3.1, §3.5, §6.1, §6.2)

-- One scan of a connected inbox (manual or incremental). The cursor lets the next scan
-- continue where this one stopped instead of re-reading the whole mailbox.
CREATE TABLE email_scan_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    trigger TEXT NOT NULL,
    cursor_before TEXT,
    cursor_after TEXT,
    status TEXT NOT NULL DEFAULT 'RUNNING',
    messages_seen INTEGER NOT NULL DEFAULT 0,
    error_code TEXT, -- a safe code, never a provider error body
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,

    CONSTRAINT scan_runs_connection_owner_fk
        FOREIGN KEY (user_id, connection_id)
        REFERENCES connections(user_id, id) ON DELETE CASCADE,
    CONSTRAINT scan_runs_trigger_valid CHECK (trigger IN ('INITIAL', 'MANUAL', 'SCHEDULED')),
    CONSTRAINT scan_runs_status_valid CHECK (
        status IN ('RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT scan_runs_messages_nonnegative CHECK (messages_seen >= 0),
    CONSTRAINT scan_runs_completed_after_started CHECK (
        completed_at IS NULL OR completed_at >= started_at
    )
);

-- Only one scan at a time per connection.
CREATE UNIQUE INDEX scan_runs_one_running_idx
    ON email_scan_runs (connection_id)
    WHERE status = 'RUNNING';
CREATE INDEX scan_runs_by_connection_idx
    ON email_scan_runs (user_id, connection_id, started_at DESC);

-- One provider message Fortis has looked at: ids and a hash only, NOT the email body.
-- The unique (connection, message id) rule is what stops the same email being processed twice.
CREATE TABLE email_message_refs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    connection_id UUID NOT NULL,
    scan_run_id UUID,
    provider_message_id TEXT NOT NULL,
    received_at TIMESTAMPTZ,
    content_sha256 TEXT,
    processed_at TIMESTAMPTZ,
    outcome TEXT NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT message_refs_connection_owner_fk
        FOREIGN KEY (user_id, connection_id)
        REFERENCES connections(user_id, id) ON DELETE CASCADE,
    CONSTRAINT message_refs_scan_fk
        FOREIGN KEY (scan_run_id) REFERENCES email_scan_runs(id) ON DELETE SET NULL,
    CONSTRAINT message_refs_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT message_refs_once_per_connection UNIQUE (connection_id, provider_message_id),
    CONSTRAINT message_refs_sha256_format CHECK (
        content_sha256 IS NULL OR content_sha256 ~ '^[0-9a-f]{64}$'
    ),
    CONSTRAINT message_refs_outcome_valid CHECK (
        outcome IN ('PENDING', 'NOT_BILLING', 'CANDIDATE_CREATED', 'DUPLICATE', 'FAILED')
    )
);

-- What the Discovery Agent PROPOSED. Kept separate from subscriptions because the LLM can be
-- wrong: nothing becomes a subscription until the user confirms or corrects it (§3.1).
CREATE TABLE discovery_candidates (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    evidence_id UUID,
    message_ref_id UUID,
    proposed_fields_json JSONB NOT NULL, -- merchant, plan, amount (decimal string), currency, ...
    unknown_fields JSONB NOT NULL DEFAULT '[]'::JSONB, -- fields the agent could not find
    quality TEXT NOT NULL,
    extraction_version TEXT NOT NULL,
    model_id TEXT,
    review_status TEXT NOT NULL DEFAULT 'PENDING_USER_REVIEW',
    reviewed_at TIMESTAMPTZ,
    subscription_id UUID, -- set when the user confirmed it into a subscription
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT candidates_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT candidates_evidence_owner_fk
        FOREIGN KEY (user_id, evidence_id)
        REFERENCES evidence(user_id, id) ON DELETE SET NULL (evidence_id),
    CONSTRAINT candidates_message_owner_fk
        FOREIGN KEY (user_id, message_ref_id)
        REFERENCES email_message_refs(user_id, id) ON DELETE SET NULL (message_ref_id),
    CONSTRAINT candidates_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE SET NULL (subscription_id),
    CONSTRAINT candidates_has_source CHECK (
        evidence_id IS NOT NULL OR message_ref_id IS NOT NULL
    ),
    CONSTRAINT candidates_fields_object CHECK (jsonb_typeof(proposed_fields_json) = 'object'),
    CONSTRAINT candidates_unknown_array CHECK (jsonb_typeof(unknown_fields) = 'array'),
    CONSTRAINT candidates_quality_valid CHECK (quality IN ('COMPLETE', 'PARTIAL', 'AMBIGUOUS')),
    CONSTRAINT candidates_review_valid CHECK (
        review_status IN ('PENDING_USER_REVIEW', 'CONFIRMED', 'CORRECTED', 'REJECTED', 'EXPIRED')
    ),
    CONSTRAINT candidates_review_has_time CHECK (
        review_status = 'PENDING_USER_REVIEW' OR review_status = 'EXPIRED' OR reviewed_at IS NOT NULL
    ),
    CONSTRAINT candidates_confirmed_has_subscription CHECK (
        review_status NOT IN ('CONFIRMED', 'CORRECTED') OR subscription_id IS NOT NULL
    )
);

-- One candidate per evidence document.
CREATE UNIQUE INDEX candidates_one_per_evidence_idx
    ON discovery_candidates (user_id, evidence_id)
    WHERE evidence_id IS NOT NULL;
CREATE INDEX candidates_pending_idx
    ON discovery_candidates (user_id, created_at DESC)
    WHERE review_status = 'PENDING_USER_REVIEW';

-- A user's chat conversation with the Chatbot Agent.
CREATE TABLE chat_sessions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_message_at TIMESTAMPTZ,
    retention_until TIMESTAMPTZ, -- chats are deleted after this (ARCHITECTURE.md §20)

    CONSTRAINT chat_sessions_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT chat_sessions_user_id_unique UNIQUE (user_id, id)
);

-- One message in a chat. Tool results are stored as references, not copies of user data.
CREATE TABLE chat_messages (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    session_id UUID NOT NULL,
    role TEXT NOT NULL,
    content TEXT, -- user question or assistant answer; NULL for tool-call rows
    tool_names_json JSONB NOT NULL DEFAULT '[]'::JSONB,
    agent_run_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT chat_messages_session_owner_fk
        FOREIGN KEY (user_id, session_id)
        REFERENCES chat_sessions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_messages_agent_run_fk
        FOREIGN KEY (agent_run_id) REFERENCES agent_runs(id) ON DELETE SET NULL,
    CONSTRAINT chat_messages_role_valid CHECK (role IN ('USER', 'ASSISTANT', 'TOOL')),
    CONSTRAINT chat_messages_content_length CHECK (
        content IS NULL OR char_length(content) <= 8000
    ),
    CONSTRAINT chat_messages_tools_array CHECK (jsonb_typeof(tool_names_json) = 'array')
);

CREATE INDEX chat_messages_by_session_idx
    ON chat_messages (session_id, created_at);
