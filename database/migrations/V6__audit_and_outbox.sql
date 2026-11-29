-- Approval and workflow audit

-- Stores user approval decisions for guided actions. This table records approval;
-- it does not perform cancellation or contact a merchant.
CREATE TABLE action_approvals (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    action_type TEXT NOT NULL,
    target_id UUID,
    approval_at TIMESTAMPTZ,
    status TEXT NOT NULL DEFAULT 'PENDING',
    outcome JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT approvals_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT approvals_action_valid CHECK (
        action_type IN (
            'CANCEL_SUBSCRIPTION_GUIDANCE',
            'CONTACT_MERCHANT_GUIDANCE',
            'OTHER'
        )
    ),
    CONSTRAINT approvals_status_valid CHECK (
        status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'COMPLETED', 'FAILED')
    ),
    CONSTRAINT approvals_pending_has_no_time CHECK (
        status <> 'PENDING' OR approval_at IS NULL
    )
);

CREATE INDEX approvals_by_user_status_idx
    ON action_approvals (user_id, status, created_at DESC);

-- Stores minimal metadata about each LLM agent call, for operations and audit
-- (ARCHITECTURE.md §6.2). It never stores private prompts or raw emails: only references,
-- versions, tool names and timings. user_id is NULL for runs that serve no single user
-- (e.g. Research Agent lookups of public prices).
CREATE TABLE agent_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID,
    agent_role TEXT NOT NULL,
    request_id TEXT NOT NULL,
    model_id TEXT NOT NULL, -- e.g. openai/gpt-oss-120b (from configuration, never hard-coded)
    prompt_version TEXT NOT NULL,
    tool_names_json JSONB NOT NULL DEFAULT '[]'::JSONB, -- tools the model called, in order
    status TEXT NOT NULL,
    latency_ms INTEGER,
    input_ref TEXT, -- reference to protected input, never the input itself
    audit_ref TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT agent_runs_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT agent_runs_role_valid CHECK (
        agent_role IN ('DISCOVERY', 'RESEARCH', 'RECOMMENDATION', 'CHATBOT')
    ),
    CONSTRAINT agent_runs_status_valid CHECK (
        status IN ('SUCCEEDED', 'FAILED', 'REJECTED_BY_VALIDATOR', 'TIMED_OUT', 'FALLBACK_USED')
    ),
    CONSTRAINT agent_runs_tools_array CHECK (jsonb_typeof(tool_names_json) = 'array'),
    CONSTRAINT agent_runs_latency_nonnegative CHECK (
        latency_ms IS NULL OR latency_ms >= 0
    )
);

CREATE UNIQUE INDEX agent_runs_request_once_idx
    ON agent_runs (agent_role, request_id);
CREATE INDEX agent_runs_by_user_role_idx
    ON agent_runs (user_id, agent_role, created_at DESC);

-- Stores work that a background worker should process after the database transaction commits.
CREATE TABLE outbox_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    idempotency_key TEXT NOT NULL, -- Stable key supplied by the producer to prevent duplicates.
    event_type TEXT NOT NULL,
    aggregate_id UUID NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    retry_count INTEGER NOT NULL DEFAULT 0,
    processed_at TIMESTAMPTZ,
    error_status TEXT,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT outbox_idempotency_key_unique UNIQUE (idempotency_key),
    CONSTRAINT outbox_retry_count_nonnegative CHECK (retry_count >= 0)
);

CREATE INDEX outbox_waiting_to_process_idx
    ON outbox_events (available_at, created_at)
    WHERE processed_at IS NULL;

-- One logical reminder occurrence, e.g. "3 days before the Canva renewal on 2026-12-21".
-- The backend inserts the reminder AND its outbox_events row in ONE transaction; the unique
-- identity below stops duplicates even if the scheduler runs twice (ARCHITECTURE.md §6.4).
-- Delivery is at-least-once with best-effort dedupe, not end-to-end exactly-once.
CREATE TABLE reminders (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID NOT NULL,
    kind TEXT NOT NULL,
    target_date DATE NOT NULL, -- the renewal/trial-end date, in the subscription's local calendar
    lead_days SMALLINT NOT NULL, -- how many days before target_date the reminder fires
    due_at TIMESTAMPTZ NOT NULL,
    state TEXT NOT NULL DEFAULT 'SCHEDULED',
    outbox_event_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT reminders_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT reminders_outbox_fk
        FOREIGN KEY (outbox_event_id) REFERENCES outbox_events(id) ON DELETE SET NULL,
    CONSTRAINT reminders_identity_unique
        UNIQUE (user_id, subscription_id, kind, target_date, lead_days),
    CONSTRAINT reminders_kind_valid CHECK (
        kind IN ('RENEWAL', 'TRIAL_END', 'PRICE_CHANGE')
    ),
    CONSTRAINT reminders_lead_days_range CHECK (lead_days BETWEEN 0 AND 90),
    CONSTRAINT reminders_state_valid CHECK (
        state IN ('SCHEDULED', 'QUEUED', 'SENT', 'CANCELLED', 'SUPPRESSED', 'FAILED')
    )
);

CREATE INDEX reminders_due_idx
    ON reminders (due_at)
    WHERE state = 'SCHEDULED';
