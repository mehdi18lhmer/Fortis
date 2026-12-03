-- Recommendations and user feedback (ARCHITECTURE.md §6.2, §10)

-- Stores one validated, auditable suggestion. It is NEVER a payment or cancellation action:
-- Fortis only suggests, the user decides. The Recommendation Agent (LLM) proposes it, the
-- deterministic validators check it, and these columns record exactly what produced it.
-- Its value-assessment link must match the same user and subscription.
CREATE TABLE recommendations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID,
    assessment_id UUID, -- the value_assessments row the suggestion is based on
    action TEXT NOT NULL,
    explanation TEXT NOT NULL,
    reason_codes JSONB NOT NULL DEFAULT '[]'::JSONB,
    evidence_refs JSONB NOT NULL DEFAULT '[]'::JSONB, -- evidence / research finding ids cited
    requires_user_approval BOOLEAN NOT NULL DEFAULT true,
    model_version TEXT, -- NULL when a deterministic template wrote the explanation
    prompt_version TEXT,
    policy_version TEXT,
    status TEXT NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT recommendations_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT recommendations_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id)
        ON DELETE SET NULL (subscription_id),
    CONSTRAINT recommendations_assessment_owner_fk
        FOREIGN KEY (user_id, assessment_id, subscription_id)
        REFERENCES value_assessments(user_id, id, subscription_id)
        ON DELETE SET NULL (assessment_id),
    CONSTRAINT recommendations_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT recommendations_action_valid CHECK (
        action IN ('KEEP', 'REVIEW', 'DOWNGRADE', 'COMPARE_ALTERNATIVE', 'CONSIDER_CANCELLATION')
    ),
    CONSTRAINT recommendations_status_valid CHECK (
        status IN ('DRAFT', 'PRESENTED', 'DISMISSED', 'ACCEPTED', 'EXPIRED')
    ),
    CONSTRAINT recommendations_reason_codes_array CHECK (
        jsonb_typeof(reason_codes) = 'array'
    ),
    CONSTRAINT recommendations_evidence_refs_array CHECK (
        jsonb_typeof(evidence_refs) = 'array'
    ),
    -- An LLM-written explanation must say which prompt produced it (traceability).
    CONSTRAINT recommendations_model_has_prompt CHECK (
        model_version IS NULL OR prompt_version IS NOT NULL
    )
);

CREATE INDEX recommendations_by_user_status_idx
    ON recommendations (user_id, status, created_at DESC);
CREATE INDEX recommendations_by_subscription_idx
    ON recommendations (user_id, subscription_id, created_at DESC);

-- Stores the user's rating, correction, or reported response to a recommendation.
CREATE TABLE recommendation_feedback (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    recommendation_id UUID NOT NULL,
    helpfulness SMALLINT,
    corrected_value_level TEXT, -- the level the user thinks is right, if they disagree
    user_reported_action TEXT,
    comments TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT feedback_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT feedback_recommendation_owner_fk
        FOREIGN KEY (user_id, recommendation_id)
        REFERENCES recommendations(user_id, id) ON DELETE CASCADE,
    CONSTRAINT feedback_helpfulness_range CHECK (
        helpfulness IS NULL OR helpfulness BETWEEN 1 AND 5
    ),
    CONSTRAINT feedback_value_level_valid CHECK (
        corrected_value_level IS NULL OR corrected_value_level IN ('HIGH', 'MODERATE', 'LOW')
    ),
    CONSTRAINT feedback_action_valid CHECK (
        user_reported_action IS NULL OR user_reported_action IN (
            'KEPT', 'REVIEWED', 'DOWNGRADED', 'CANCEL_REQUESTED', 'CANCELLED_REPORTED',
            'REPLACED', 'NO_ACTION', 'OTHER'
        )
    ),
    CONSTRAINT feedback_comments_length CHECK (
        comments IS NULL OR char_length(comments) <= 2000
    )
);

CREATE INDEX feedback_by_recommendation_idx
    ON recommendation_feedback (user_id, recommendation_id, created_at DESC);
