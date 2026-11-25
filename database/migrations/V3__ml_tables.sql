-- Machine-learning inputs and predictions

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

-- Stores one versioned set of the seven semantic model features for a subscription window.
-- It points to both the owning user and that user's subscription.
CREATE TABLE subscription_features (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID NOT NULL,
    window_start DATE NOT NULL,
    window_end DATE NOT NULL,
    monthly_equivalent_price NUMERIC(19, 6),
    monthly_usage_hours NUMERIC(12, 4),
    weekly_usage NUMERIC(12, 4),
    weekly_usage_unit TEXT NOT NULL DEFAULT 'HOURS', -- Defines the unit of weekly_usage.
    usage_frequency NUMERIC(12, 4),
    price_change_indicator TEXT NOT NULL,
    interest_relevance_score NUMERIC(5, 4),
    subscription_duration NUMERIC(12, 4),
    feature_json JSONB NOT NULL DEFAULT '{}'::JSONB,
    missingness_mask JSONB NOT NULL, -- Marks features that were unknown when this snapshot was built.
    coverage TEXT NOT NULL,
    feature_version TEXT NOT NULL,
    evidence_refs JSONB NOT NULL DEFAULT '[]'::JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT features_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT features_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT features_user_id_subscription_unique
        UNIQUE (user_id, id, subscription_id),
    CONSTRAINT features_window_valid CHECK (window_end >= window_start),
    CONSTRAINT features_price_nonnegative CHECK (
        monthly_equivalent_price IS NULL OR monthly_equivalent_price >= 0
    ),
    CONSTRAINT features_monthly_hours_nonnegative CHECK (
        monthly_usage_hours IS NULL OR monthly_usage_hours >= 0
    ),
    CONSTRAINT features_weekly_usage_nonnegative CHECK (
        weekly_usage IS NULL OR weekly_usage >= 0
    ),
    CONSTRAINT features_usage_frequency_nonnegative CHECK (
        usage_frequency IS NULL OR usage_frequency >= 0
    ),
    CONSTRAINT features_duration_nonnegative CHECK (
        subscription_duration IS NULL OR subscription_duration >= 0
    ),
    CONSTRAINT features_usage_unit_valid CHECK (
        weekly_usage_unit IN ('HOURS', 'SESSIONS')
    ),
    CONSTRAINT features_price_change_valid CHECK (
        price_change_indicator IN ('INCREASED', 'DECREASED', 'UNCHANGED', 'UNKNOWN')
    ),
    CONSTRAINT features_interest_score_range CHECK (
        interest_relevance_score IS NULL OR interest_relevance_score BETWEEN 0 AND 1
    ),
    CONSTRAINT features_missingness_object CHECK (
        jsonb_typeof(missingness_mask) = 'object'
    ),
    CONSTRAINT features_evidence_refs_array CHECK (
        jsonb_typeof(evidence_refs) = 'array'
    ),
    CONSTRAINT features_coverage_valid CHECK (
        coverage IN (
            'UNKNOWN', 'NONE_CONNECTED', 'PARTIAL',
            'ADEQUATE_FOR_WINDOW', 'STALE', 'REVOKED'
        )
    )
);

CREATE INDEX features_by_subscription_window_idx
    ON subscription_features (user_id, subscription_id, window_end DESC);

-- Stores a model result or an abstention and links it to the exact feature snapshot used.
CREATE TABLE classification_predictions (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    subscription_id UUID NOT NULL,
    feature_snapshot_id UUID NOT NULL,
    model_version TEXT NOT NULL,
    prediction_status TEXT NOT NULL,
    predicted_class TEXT,
    scores JSONB, -- Class scores returned by the model; not user-facing probabilities by default.
    coverage TEXT NOT NULL,
    abstention_reason TEXT,
    inferred_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    CONSTRAINT predictions_user_fk
        FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    CONSTRAINT predictions_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id)
        REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    CONSTRAINT predictions_feature_owner_fk
        FOREIGN KEY (user_id, feature_snapshot_id, subscription_id)
        REFERENCES subscription_features(user_id, id, subscription_id) ON DELETE CASCADE,
    CONSTRAINT predictions_user_id_subscription_unique
        UNIQUE (user_id, id, subscription_id),
    CONSTRAINT predictions_status_valid CHECK (
        prediction_status IN ('CLASSIFIED', 'ABSTAINED')
    ),
    CONSTRAINT predictions_class_valid CHECK (
        predicted_class IS NULL OR predicted_class IN (
            'HIGH_VALUE_USAGE', 'MODERATE_VALUE_USAGE', 'LOW_VALUE_USAGE'
        )
    ),
    CONSTRAINT predictions_outcome_consistent CHECK (
        (prediction_status = 'CLASSIFIED'
            AND predicted_class IS NOT NULL
            AND abstention_reason IS NULL)
        OR
        (prediction_status = 'ABSTAINED'
            AND predicted_class IS NULL
            AND abstention_reason IS NOT NULL)
    ),
    CONSTRAINT predictions_abstention_reason_valid CHECK (
        abstention_reason IS NULL OR abstention_reason IN (
            'INSUFFICIENT_EVIDENCE', 'INSUFFICIENT_USAGE_COVERAGE',
            'STALE_DATA', 'UNSUPPORTED_FEATURES', 'MODEL_UNAVAILABLE', 'OTHER'
        )
    ),
    CONSTRAINT predictions_scores_valid CHECK (
        scores IS NULL OR (
            jsonb_typeof(scores) = 'object'
            AND scores ? 'HIGH_VALUE_USAGE'
            AND scores ? 'MODERATE_VALUE_USAGE'
            AND scores ? 'LOW_VALUE_USAGE'
        )
    ),
    CONSTRAINT predictions_coverage_valid CHECK (
        coverage IN (
            'UNKNOWN', 'NONE_CONNECTED', 'PARTIAL',
            'ADEQUATE_FOR_WINDOW', 'STALE', 'REVOKED'
        )
    )
);

CREATE INDEX predictions_by_subscription_idx
    ON classification_predictions (user_id, subscription_id, inferred_at DESC);
