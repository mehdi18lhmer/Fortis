-- Integrity and traceability for the replacement V1–V7 baseline (ADR 0004).
-- This is NOT an upgrade from the former MLP schema. See database/README.md.

-- NUMERIC NaN compares greater than finite numbers, so >= 0 alone is insufficient.
ALTER TABLE subscriptions DROP CONSTRAINT subscriptions_amount_nonnegative,
    ADD CONSTRAINT subscriptions_amount_nonnegative
        CHECK (amount IS NULL OR (amount >= 0 AND amount <> 'NaN'::NUMERIC));
ALTER TABLE subscription_charges DROP CONSTRAINT charges_amount_nonnegative,
    ADD CONSTRAINT charges_amount_nonnegative CHECK (amount >= 0 AND amount <> 'NaN'::NUMERIC);
ALTER TABLE research_findings DROP CONSTRAINT findings_amount_nonnegative,
    ADD CONSTRAINT findings_amount_nonnegative
        CHECK (claimed_amount IS NULL OR (claimed_amount >= 0 AND claimed_amount <> 'NaN'::NUMERIC));

-- Nullable subscription links must not bypass owner/existence checks under MATCH SIMPLE.
ALTER TABLE value_assessments
    ADD CONSTRAINT value_assessments_user_id_unique UNIQUE (user_id, id),
    ADD CONSTRAINT value_assessments_user_id_analysis_unique UNIQUE (user_id, id, analysis_run_id);
ALTER TABLE recommendations
    ADD CONSTRAINT recommendations_assessment_user_fk
        FOREIGN KEY (user_id, assessment_id) REFERENCES value_assessments(user_id, id)
        ON DELETE SET NULL (assessment_id),
    ADD CONSTRAINT recommendations_user_id_subscription_unique UNIQUE (user_id, id, subscription_id);

ALTER TABLE email_scan_runs
    ADD CONSTRAINT scan_runs_user_id_connection_unique UNIQUE (user_id, id, connection_id);
ALTER TABLE email_message_refs DROP CONSTRAINT message_refs_scan_fk,
    ADD CONSTRAINT message_refs_scan_fk
        FOREIGN KEY (user_id, scan_run_id, connection_id)
        REFERENCES email_scan_runs(user_id, id, connection_id)
        ON DELETE SET NULL (scan_run_id);

-- Proposals depend on their source and, once confirmed, their subscription. SET NULL
-- contradicted candidates_has_source / candidates_confirmed_has_subscription and blocked deletion.
ALTER TABLE discovery_candidates
    DROP CONSTRAINT candidates_evidence_owner_fk,
    DROP CONSTRAINT candidates_message_owner_fk,
    DROP CONSTRAINT candidates_subscription_owner_fk,
    ADD CONSTRAINT candidates_evidence_owner_fk
        FOREIGN KEY (user_id, evidence_id) REFERENCES evidence(user_id, id) ON DELETE CASCADE,
    ADD CONSTRAINT candidates_message_owner_fk
        FOREIGN KEY (user_id, message_ref_id) REFERENCES email_message_refs(user_id, id) ON DELETE CASCADE,
    ADD CONSTRAINT candidates_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id) REFERENCES subscriptions(user_id, id) ON DELETE CASCADE;
CREATE UNIQUE INDEX candidates_one_per_message_idx
    ON discovery_candidates (user_id, message_ref_id) WHERE message_ref_id IS NOT NULL;

-- The model and prompt versions already exist. Existing runs explicitly retain an unknown
-- implementation version; new producers must provide the actual agent version (no default).
ALTER TABLE agent_runs
    ADD COLUMN agent_version TEXT NOT NULL DEFAULT 'legacy-unrecorded',
    ADD COLUMN input_evidence_id UUID,
    ADD COLUMN subscription_id UUID,
    ADD COLUMN analysis_run_id UUID,
    ADD COLUMN assessment_id UUID,
    ADD COLUMN output_ref TEXT, -- protected output reference, never a private prompt/document body
    ADD COLUMN abstention_reason TEXT;
ALTER TABLE agent_runs ALTER COLUMN agent_version DROP DEFAULT;
ALTER TABLE agent_runs DROP CONSTRAINT agent_runs_status_valid,
    ADD CONSTRAINT agent_runs_status_valid CHECK (
        status IN ('SUCCEEDED', 'FAILED', 'REJECTED_BY_VALIDATOR', 'TIMED_OUT', 'FALLBACK_USED', 'ABSTAINED')
    ),
    ADD CONSTRAINT agent_runs_version_not_blank CHECK (btrim(agent_version) <> ''),
    ADD CONSTRAINT agent_runs_abstention_consistent CHECK (
        (status = 'ABSTAINED' AND abstention_reason IS NOT NULL AND btrim(abstention_reason) <> '')
        OR (status <> 'ABSTAINED' AND abstention_reason IS NULL)
    ),
    ADD CONSTRAINT agent_runs_private_inputs_have_owner CHECK (
        user_id IS NOT NULL OR
        (input_evidence_id IS NULL AND subscription_id IS NULL AND analysis_run_id IS NULL AND assessment_id IS NULL)
    ),
    ADD CONSTRAINT agent_runs_user_id_unique UNIQUE (user_id, id),
    ADD CONSTRAINT agent_runs_user_id_subscription_unique UNIQUE (user_id, id, subscription_id),
    ADD CONSTRAINT agent_runs_user_id_assessment_unique UNIQUE (user_id, id, assessment_id),
    ADD CONSTRAINT agent_runs_user_id_evidence_unique UNIQUE (user_id, id, input_evidence_id),
    ADD CONSTRAINT agent_runs_evidence_owner_fk
        FOREIGN KEY (user_id, input_evidence_id) REFERENCES evidence(user_id, id)
        ON DELETE SET NULL (input_evidence_id),
    ADD CONSTRAINT agent_runs_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id) REFERENCES subscriptions(user_id, id)
        ON DELETE SET NULL (subscription_id),
    ADD CONSTRAINT agent_runs_analysis_owner_fk
        FOREIGN KEY (user_id, analysis_run_id) REFERENCES analysis_runs(user_id, id)
        ON DELETE SET NULL (analysis_run_id),
    ADD CONSTRAINT agent_runs_assessment_owner_fk
        FOREIGN KEY (user_id, assessment_id) REFERENCES value_assessments(user_id, id)
        ON DELETE SET NULL (assessment_id),
    ADD CONSTRAINT agent_runs_assessment_subscription_fk
        FOREIGN KEY (user_id, assessment_id, subscription_id)
        REFERENCES value_assessments(user_id, id, subscription_id)
        ON DELETE SET NULL (assessment_id),
    ADD CONSTRAINT agent_runs_assessment_analysis_fk
        FOREIGN KEY (user_id, assessment_id, analysis_run_id)
        REFERENCES value_assessments(user_id, id, analysis_run_id)
        ON DELETE SET NULL (assessment_id);

ALTER TABLE chat_messages DROP CONSTRAINT chat_messages_agent_run_fk,
    ADD CONSTRAINT chat_messages_agent_run_fk
        FOREIGN KEY (user_id, agent_run_id) REFERENCES agent_runs(user_id, id)
        ON DELETE SET NULL (agent_run_id);

ALTER TABLE discovery_candidates ADD COLUMN agent_run_id UUID,
    ADD CONSTRAINT candidates_agent_owner_fk
        FOREIGN KEY (user_id, agent_run_id) REFERENCES agent_runs(user_id, id)
        ON DELETE SET NULL (agent_run_id),
    ADD CONSTRAINT candidates_agent_evidence_fk
        FOREIGN KEY (user_id, agent_run_id, evidence_id)
        REFERENCES agent_runs(user_id, id, input_evidence_id)
        ON DELETE SET NULL (agent_run_id);
ALTER TABLE recommendations ADD COLUMN agent_run_id UUID,
    ADD CONSTRAINT recommendations_agent_owner_fk
        FOREIGN KEY (user_id, agent_run_id) REFERENCES agent_runs(user_id, id)
        ON DELETE SET NULL (agent_run_id),
    ADD CONSTRAINT recommendations_agent_subscription_fk
        FOREIGN KEY (user_id, agent_run_id, subscription_id)
        REFERENCES agent_runs(user_id, id, subscription_id)
        ON DELETE SET NULL (agent_run_id),
    ADD CONSTRAINT recommendations_agent_assessment_fk
        FOREIGN KEY (user_id, agent_run_id, assessment_id)
        REFERENCES agent_runs(user_id, id, assessment_id)
        ON DELETE SET NULL (agent_run_id);
CREATE INDEX candidates_by_agent_run_idx ON discovery_candidates (user_id, agent_run_id) WHERE agent_run_id IS NOT NULL;
CREATE INDEX recommendations_by_agent_run_idx ON recommendations (user_id, agent_run_id) WHERE agent_run_id IS NOT NULL;

-- Replace the untyped target with provable ownership links. Refuse ambiguous/orphaned
-- legacy targets instead of guessing or dropping audit history.
ALTER TABLE action_approvals
    ADD COLUMN subscription_id UUID,
    ADD COLUMN recommendation_id UUID,
    ADD COLUMN decided_at TIMESTAMPTZ;
DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM action_approvals a
        WHERE a.target_id IS NULL OR
              (EXISTS (SELECT 1 FROM subscriptions s WHERE (s.user_id, s.id) = (a.user_id, a.target_id))) =
              (EXISTS (SELECT 1 FROM recommendations r WHERE (r.user_id, r.id) = (a.user_id, a.target_id)))
    ) THEN
        RAISE EXCEPTION 'Reconcile NULL, orphaned, cross-user or ambiguous approval target_id values before V8';
    END IF;
END $$;
UPDATE action_approvals a SET subscription_id = s.id
FROM subscriptions s WHERE (s.user_id, s.id) = (a.user_id, a.target_id);
UPDATE action_approvals a SET recommendation_id = r.id
FROM recommendations r WHERE (r.user_id, r.id) = (a.user_id, a.target_id);
UPDATE action_approvals SET decided_at = approval_at
WHERE status IN ('APPROVED', 'COMPLETED', 'FAILED');
-- Rejected/expired legacy rows without a decision time need explicit reconciliation.
ALTER TABLE action_approvals
    DROP COLUMN target_id,
    DROP CONSTRAINT approvals_pending_has_no_time,
    ADD CONSTRAINT approvals_subscription_owner_fk
        FOREIGN KEY (user_id, subscription_id) REFERENCES subscriptions(user_id, id) ON DELETE CASCADE,
    ADD CONSTRAINT approvals_recommendation_owner_fk
        FOREIGN KEY (user_id, recommendation_id) REFERENCES recommendations(user_id, id) ON DELETE CASCADE,
    ADD CONSTRAINT approvals_recommendation_subscription_fk
        FOREIGN KEY (user_id, recommendation_id, subscription_id)
        REFERENCES recommendations(user_id, id, subscription_id) ON DELETE CASCADE,
    ADD CONSTRAINT approvals_has_target CHECK (subscription_id IS NOT NULL OR recommendation_id IS NOT NULL),
    ADD CONSTRAINT approvals_timestamps_consistent CHECK (
        (status = 'PENDING' AND decided_at IS NULL AND approval_at IS NULL)
        OR (status IN ('REJECTED', 'EXPIRED') AND decided_at IS NOT NULL AND approval_at IS NULL)
        OR (status IN ('APPROVED', 'COMPLETED', 'FAILED')
            AND decided_at IS NOT NULL AND approval_at IS NOT NULL AND approval_at = decided_at)
    ),
    ADD CONSTRAINT approvals_decided_after_created CHECK (decided_at IS NULL OR decided_at >= created_at);
CREATE INDEX approvals_by_recommendation_idx
    ON action_approvals (user_id, recommendation_id) WHERE recommendation_id IS NOT NULL;

-- Payload versions describe the event contract, not retry attempts. A retry keeps the
-- original idempotency key and version. Event types/transaction boundaries: database/README.md.
ALTER TABLE outbox_events ADD COLUMN payload_version SMALLINT NOT NULL DEFAULT 1,
    ADD CONSTRAINT outbox_payload_version_positive CHECK (payload_version > 0);
