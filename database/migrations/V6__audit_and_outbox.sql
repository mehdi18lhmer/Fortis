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

-- Stores minimal run metadata for auditing AI and ML tasks without storing private prompts.
CREATE TABLE agent_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    task_type TEXT NOT NULL,
    model_version TEXT,
    input_ref TEXT,
    result_status TEXT NOT NULL,
    duration_ms INTEGER,
    audit_ref TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT agent_runs_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT agent_runs_task_valid CHECK (
        task_type IN ('DISCOVERY', 'RECOMMENDATION', 'CLASSIFICATION', 'OTHER')
    ),
    CONSTRAINT agent_runs_result_valid CHECK (
        result_status IN ('SUCCEEDED', 'FAILED', 'ABSTAINED', 'REJECTED')
    ),
    CONSTRAINT agent_runs_duration_nonnegative CHECK (
        duration_ms IS NULL OR duration_ms >= 0
    )
);

CREATE INDEX agent_runs_by_user_task_idx
    ON agent_runs (user_id, task_type, created_at DESC);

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
