-- The orchestrator's record of every workflow run (ARCHITECTURE.md §3.6, ADR 0008).
--
-- A run is one pass through a workflow defined in code (com.fortis.orchestration.Workflow), e.g.
-- RECEIPT: DISCOVERY -> USER_REVIEW -> ANALYSIS. Every step is created when the run starts, so the
-- whole plan is visible. A JOB step is done by an outbox worker: job_key is the idempotency key of
-- its outbox event, which is how a worker's report finds its step. A USER_GATE step waits for the
-- user (confirm / reject). Only ids and safe codes are stored: never receipt text or AI output.
CREATE TABLE workflow_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    workflow TEXT NOT NULL,
    definition_version TEXT NOT NULL,
    subject_id UUID NOT NULL,        -- what the run is about: evidence, user, research lookup, connection
    trigger TEXT NOT NULL,           -- UPLOAD, GMAIL, DAILY, QUESTIONNAIRE, USER, INITIAL, MANUAL, ...
    status TEXT NOT NULL,
    current_step TEXT,
    outcome TEXT,                    -- a safe code: SUBSCRIPTION_CONFIRMED, NOT_A_SUBSCRIPTION, AI_HTTP_503, ...
    started_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    finished_at TIMESTAMPTZ,

    CONSTRAINT workflow_runs_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT workflow_runs_workflow_valid CHECK (workflow IN ('RECEIPT', 'ANALYSIS', 'PRICE_CHECK', 'GMAIL_SCAN')),
    CONSTRAINT workflow_runs_status_valid CHECK (status IN ('RUNNING', 'WAITING_FOR_USER', 'COMPLETED', 'FAILED')),
    CONSTRAINT workflow_runs_trigger_format CHECK (trigger ~ '^[A-Z_]{1,40}$'),
    CONSTRAINT workflow_runs_outcome_format CHECK (outcome IS NULL OR outcome ~ '^[A-Z0-9_]{1,60}$'),
    CONSTRAINT workflow_runs_finished CHECK ((status IN ('COMPLETED', 'FAILED')) = (finished_at IS NOT NULL))
);

CREATE INDEX workflow_runs_user_idx ON workflow_runs (user_id, started_at DESC);
CREATE INDEX workflow_runs_subject_idx ON workflow_runs (workflow, subject_id);
CREATE INDEX workflow_runs_finished_idx ON workflow_runs (finished_at) WHERE finished_at IS NOT NULL;

CREATE TABLE workflow_steps (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    run_id UUID NOT NULL,
    position INTEGER NOT NULL,
    step TEXT NOT NULL,
    kind TEXT NOT NULL,
    status TEXT NOT NULL,
    job_key TEXT,                    -- outbox_events.idempotency_key of the job doing this step
    attempts INTEGER NOT NULL DEFAULT 0,
    error_code TEXT,
    outcome TEXT,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,

    CONSTRAINT workflow_steps_run_fk FOREIGN KEY (run_id) REFERENCES workflow_runs(id) ON DELETE CASCADE,
    CONSTRAINT workflow_steps_position_unique UNIQUE (run_id, position),
    CONSTRAINT workflow_steps_job_key_unique UNIQUE (job_key),
    CONSTRAINT workflow_steps_kind_valid CHECK (kind IN ('JOB', 'USER_GATE')),
    CONSTRAINT workflow_steps_status_valid CHECK (
        status IN ('PENDING', 'RUNNING', 'RETRYING', 'WAITING', 'SUCCEEDED', 'FAILED', 'SKIPPED')
    ),
    CONSTRAINT workflow_steps_gate_has_no_job CHECK (kind = 'JOB' OR job_key IS NULL),
    CONSTRAINT workflow_steps_attempts CHECK (attempts >= 0),
    CONSTRAINT workflow_steps_codes CHECK (
        (error_code IS NULL OR error_code ~ '^[A-Z0-9_]{1,60}$') AND (outcome IS NULL OR outcome ~ '^[A-Z0-9_]{1,60}$')
    )
);
