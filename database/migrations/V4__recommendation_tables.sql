-- Recommendations and user feedback

-- Stores explainable suggestions. Optional model and feature links must match the same
-- user and subscription so a recommendation cannot mix records from different owners.
CREATE TABLE recommendations (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID,
    feature_snapshot_id UUID,
    prediction_id UUID,
    type TEXT NOT NULL,
    rationale TEXT NOT NULL,
    evidence_refs JSONB NOT NULL DEFAULT '[]'::JSONB,
    status TEXT NOT NULL DEFAULT 'DRAFT',
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT recommendations_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT recommendations_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id)
        ON DELETE SET NULL (subscription_id),
    CONSTRAINT recommendations_feature_owner_fk
        FOREIGN KEY (user_id, feature_snapshot_id, subscription_id)
        REFERENCES subscription_features(user_id, id, subscription_id)
        ON DELETE SET NULL (feature_snapshot_id),
    CONSTRAINT recommendations_prediction_owner_fk
        FOREIGN KEY (user_id, prediction_id, subscription_id)
        REFERENCES classification_predictions(user_id, id, subscription_id)
        ON DELETE SET NULL (prediction_id),
    CONSTRAINT recommendations_user_id_unique UNIQUE (user_id, id),
    CONSTRAINT recommendations_type_valid CHECK (
        type IN (
            'KEEP', 'REVIEW', 'CONSIDER_CANCEL', 'CONSIDER_REPLACE',
            'NEW_SERVICE', 'RENEWAL_REMINDER', 'OTHER'
        )
    ),
    CONSTRAINT recommendations_status_valid CHECK (
        status IN ('DRAFT', 'PRESENTED', 'DISMISSED', 'ACCEPTED', 'EXPIRED')
    ),
    CONSTRAINT recommendations_evidence_refs_array CHECK (
        jsonb_typeof(evidence_refs) = 'array'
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
    corrected_class TEXT,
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
    CONSTRAINT feedback_class_valid CHECK (
        corrected_class IS NULL OR corrected_class IN (
            'HIGH_VALUE_USAGE', 'MODERATE_VALUE_USAGE', 'LOW_VALUE_USAGE'
        )
    ),
    CONSTRAINT feedback_action_valid CHECK (
        user_reported_action IS NULL OR user_reported_action IN (
            'KEPT', 'REVIEWED', 'CANCEL_REQUESTED', 'CANCELLED_REPORTED',
            'REPLACED', 'NO_ACTION', 'OTHER'
        )
    )
);

CREATE INDEX feedback_by_recommendation_idx
    ON recommendation_feedback (user_id, recommendation_id, created_at DESC);
