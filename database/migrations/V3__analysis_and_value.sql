-- Preferences, questionnaire, deterministic analysis and value assessment
-- (ARCHITECTURE.md §6.2, §9; ADR 0004: the MLP and its tables were removed).

-- Stores interests the user chose to share, plus the version of those preferences.
CREATE TABLE user_preferences (
    user_id UUID PRIMARY KEY,
    declared_interests JSONB NOT NULL DEFAULT '[]'::JSONB,
    context_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    preference_version TEXT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT preferences_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT preferences_interests_array CHECK (
        jsonb_typeof(declared_interests) = 'array'
    )
);

-- Stores the user's answers about one subscription (input to the Value Assessment Policy, §9.1).
-- Every save is a new row, so the history of answers is kept; the newest row is the current one.
-- NULL means "not answered", never a default score.
CREATE TABLE questionnaire_responses (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID NOT NULL,
    importance SMALLINT, -- 1 (not important) .. 5 (very important)
    satisfaction SMALLINT, -- 1 (unhappy) .. 5 (very happy)
    affordability TEXT,
    replaceability TEXT, -- how hard it would be to replace the service
    purpose TEXT, -- personal / household / work use
    notes TEXT,
    questionnaire_version TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT questionnaire_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT questionnaire_user_id_subscription_unique
        UNIQUE (user_id, id, subscription_id),
    CONSTRAINT questionnaire_importance_range CHECK (
        importance IS NULL OR importance BETWEEN 1 AND 5
    ),
    CONSTRAINT questionnaire_satisfaction_range CHECK (
        satisfaction IS NULL OR satisfaction BETWEEN 1 AND 5
    ),
    CONSTRAINT questionnaire_affordability_valid CHECK (
        affordability IS NULL OR affordability IN ('COMFORTABLE', 'MANAGEABLE', 'STRETCH', 'UNAFFORDABLE')
    ),
    CONSTRAINT questionnaire_replaceability_valid CHECK (
        replaceability IS NULL OR replaceability IN ('EASY', 'MODERATE', 'HARD')
    ),
    CONSTRAINT questionnaire_purpose_valid CHECK (
        purpose IS NULL OR purpose IN ('PERSONAL', 'HOUSEHOLD', 'WORK', 'STUDY', 'OTHER')
    ),
    CONSTRAINT questionnaire_notes_length CHECK (
        notes IS NULL OR char_length(notes) <= 2000
    )
);

CREATE INDEX questionnaire_latest_idx
    ON questionnaire_responses (user_id, subscription_id, created_at DESC);

-- One call to the Python analysis coordinator (POST /v1/analysis/run): provenance and status.
-- request_id makes repeated client requests safe: the same request never runs twice.
CREATE TABLE analysis_runs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    request_id TEXT NOT NULL,
    as_of TIMESTAMPTZ NOT NULL, -- the "now" the analysis used
    time_zone TEXT NOT NULL, -- IANA zone used for dates, e.g. Africa/Casablanca
    run_status TEXT NOT NULL DEFAULT 'PENDING',
    component_versions JSONB NOT NULL DEFAULT '{}'::JSONB, -- analyzer name -> version
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,

    CONSTRAINT analysis_runs_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT analysis_runs_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT analysis_runs_request_unique UNIQUE (user_id, request_id),
    CONSTRAINT analysis_runs_status_valid CHECK (
        run_status IN ('PENDING', 'COMPLETED', 'PARTIAL', 'FAILED')
    ),
    CONSTRAINT analysis_runs_versions_object CHECK (
        jsonb_typeof(component_versions) = 'object'
    ),
    CONSTRAINT analysis_runs_completed_after_created CHECK (
        completed_at IS NULL OR completed_at >= created_at
    )
);

CREATE INDEX analysis_runs_by_user_time_idx
    ON analysis_runs (user_id, created_at DESC);

-- One analyzer's result for one subscription within a run (Financial, Usage or Monitoring).
CREATE TABLE analysis_results (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    analysis_run_id UUID NOT NULL,
    subscription_id UUID,
    component TEXT NOT NULL,
    structured_result_json JSONB NOT NULL,
    completeness TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT analysis_results_run_owner_fk
        FOREIGN KEY (user_id, analysis_run_id)
        REFERENCES analysis_runs(user_id, id) ON DELETE CASCADE,
    CONSTRAINT analysis_results_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT analysis_results_component_valid CHECK (
        component IN ('FINANCIAL', 'USAGE', 'MONITORING')
    ),
    CONSTRAINT analysis_results_completeness_valid CHECK (
        completeness IN ('COMPLETE', 'PARTIAL', 'INSUFFICIENT')
    ),
    CONSTRAINT analysis_results_result_object CHECK (
        jsonb_typeof(structured_result_json) = 'object'
    )
);

-- One result per component and subscription in a run (NULL subscription = user-level result).
CREATE UNIQUE INDEX analysis_results_one_per_component_idx
    ON analysis_results (analysis_run_id, component, subscription_id) NULLS NOT DISTINCT;
CREATE INDEX analysis_results_by_subscription_idx
    ON analysis_results (user_id, subscription_id, created_at DESC);

-- The ONE stable value label per assessment, read by both the dashboard and the Chatbot (§9).
-- It comes only from the versioned Python policy; no LLM writes or changes it.
CREATE TABLE value_assessments (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID NOT NULL,
    analysis_run_id UUID,
    questionnaire_response_id UUID,
    level TEXT NOT NULL,
    evidence_quality TEXT NOT NULL,
    usage_missing BOOLEAN NOT NULL, -- true = label made without usage data (provisional, §9.3)
    policy_version TEXT NOT NULL,
    reasons_json JSONB NOT NULL DEFAULT '[]'::JSONB, -- reason codes, e.g. ["LOW_OBSERVED_USAGE"]
    assessed_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT value_assessments_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT value_assessments_run_owner_fk
        FOREIGN KEY (user_id, analysis_run_id)
        REFERENCES analysis_runs(user_id, id) ON DELETE SET NULL (analysis_run_id),
    -- The answers used must belong to the same user AND the same subscription.
    CONSTRAINT value_assessments_questionnaire_owner_fk
        FOREIGN KEY (user_id, questionnaire_response_id, subscription_id)
        REFERENCES questionnaire_responses(user_id, id, subscription_id)
        ON DELETE SET NULL (questionnaire_response_id),
    CONSTRAINT value_assessments_user_id_subscription_unique
        UNIQUE (user_id, id, subscription_id),
    CONSTRAINT value_assessments_level_valid CHECK (
        level IN ('HIGH', 'MODERATE', 'LOW', 'INSUFFICIENT_EVIDENCE')
    ),
    CONSTRAINT value_assessments_quality_valid CHECK (
        evidence_quality IN ('COMPLETE', 'PARTIAL', 'INSUFFICIENT')
    ),
    CONSTRAINT value_assessments_reasons_array CHECK (
        jsonb_typeof(reasons_json) = 'array'
    )
);

CREATE INDEX value_assessments_latest_idx
    ON value_assessments (user_id, subscription_id, assessed_at DESC);
