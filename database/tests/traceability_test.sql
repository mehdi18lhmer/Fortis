-- Run after all migrations and the synthetic seed. All changes roll back.
BEGIN;

CREATE FUNCTION pg_temp.expect_rejected(label TEXT, statement TEXT, expected_constraint TEXT DEFAULT NULL)
RETURNS void AS $$
DECLARE rejected_by TEXT;
BEGIN
    BEGIN
        EXECUTE statement;
    EXCEPTION WHEN integrity_constraint_violation THEN
        GET STACKED DIAGNOSTICS rejected_by = CONSTRAINT_NAME;
        IF expected_constraint IS NOT NULL AND rejected_by IS DISTINCT FROM expected_constraint THEN
            RAISE EXCEPTION 'FAIL: % (expected %, got %)', label, expected_constraint, rejected_by;
        END IF;
        RAISE NOTICE 'PASS: %', label;
        RETURN;
    END;
    RAISE EXCEPTION 'FAIL (bad row was accepted): %', label;
END;
$$ LANGUAGE plpgsql;

SELECT pg_temp.expect_rejected('approval cannot target another user''s subscription', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id)
    VALUES ('00000000-0000-4000-8000-000000000002', 'CANCEL_SUBSCRIPTION_GUIDANCE', '30000000-0000-4000-8000-000000000001')
$sql$, 'approvals_subscription_owner_fk');
SELECT pg_temp.expect_rejected('approval cannot target another user''s recommendation', $sql$
    INSERT INTO action_approvals (user_id, action_type, recommendation_id)
    VALUES ('00000000-0000-4000-8000-000000000002', 'OTHER', '80000000-0000-4000-8000-000000000001')
$sql$, 'approvals_recommendation_owner_fk');
SELECT pg_temp.expect_rejected('approval targets must agree on the subscription', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, recommendation_id)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000002',
            '80000000-0000-4000-8000-000000000001')
$sql$, 'approvals_recommendation_subscription_fk');
SELECT pg_temp.expect_rejected('approval must identify its target', $sql$
    INSERT INTO action_approvals (user_id, action_type)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER')
$sql$, 'approvals_has_target');
SELECT pg_temp.expect_rejected('invalid approval status is rejected', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, status)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', 'CANCELLED_AUTOMATICALLY')
$sql$);
SELECT pg_temp.expect_rejected('approved decisions need an approval and decision time', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, status)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', 'APPROVED')
$sql$, 'approvals_timestamps_consistent');
SELECT pg_temp.expect_rejected('pending decisions cannot have a decision time', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, decided_at)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', now())
$sql$, 'approvals_timestamps_consistent');
SELECT pg_temp.expect_rejected('rejected decisions cannot have an approval time', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, status, decided_at, approval_at)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', 'REJECTED', now(), now())
$sql$, 'approvals_timestamps_consistent');
SELECT pg_temp.expect_rejected('approval cannot predate its creation', $sql$
    INSERT INTO action_approvals (user_id, action_type, subscription_id, status, decided_at, approval_at)
    VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001',
            'APPROVED', now() - interval '1 day', now() - interval '1 day')
$sql$, 'approvals_decided_after_created');

-- Valid affirmative and negative decisions, including a recommendation-only target.
INSERT INTO action_approvals (user_id, action_type, recommendation_id, status, decided_at, approval_at)
VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '80000000-0000-4000-8000-000000000001', 'APPROVED', now(), now());
INSERT INTO action_approvals (user_id, action_type, subscription_id, status, decided_at)
VALUES ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', 'REJECTED', now()),
       ('00000000-0000-4000-8000-000000000001', 'OTHER', '30000000-0000-4000-8000-000000000001', 'EXPIRED', now());

SELECT pg_temp.expect_rejected('agent input evidence must have the same owner', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, input_evidence_id)
    VALUES ('00000000-0000-4000-8000-000000000002', 'DISCOVERY', 'bad-evidence', 'fixture', 'v1', 'v1', 'SUCCEEDED',
            '40000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_evidence_owner_fk');
SELECT pg_temp.expect_rejected('agent analysis input must have the same owner', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, analysis_run_id)
    VALUES ('00000000-0000-4000-8000-000000000002', 'RECOMMENDATION', 'bad-analysis', 'fixture', 'v1', 'v1', 'SUCCEEDED',
            '62000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_analysis_owner_fk');
SELECT pg_temp.expect_rejected('agent assessment input must have the same owner even without a subscription', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, assessment_id)
    VALUES ('00000000-0000-4000-8000-000000000002', 'RECOMMENDATION', 'bad-assessment', 'fixture', 'v1', 'v1', 'SUCCEEDED',
            '7a000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_assessment_owner_fk');
SELECT pg_temp.expect_rejected('agent assessment must match its subscription', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, subscription_id, assessment_id)
    VALUES ('00000000-0000-4000-8000-000000000001', 'RECOMMENDATION', 'bad-snapshot', 'fixture', 'v1', 'v1', 'SUCCEEDED',
            '30000000-0000-4000-8000-000000000002', '7a000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_assessment_subscription_fk');
INSERT INTO analysis_runs (id, user_id, request_id, as_of, time_zone)
VALUES ('62000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000001', 'other-analysis', now(), 'UTC');
SELECT pg_temp.expect_rejected('agent assessment must come from its stated analysis run', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, analysis_run_id, assessment_id)
    VALUES ('00000000-0000-4000-8000-000000000001', 'RECOMMENDATION', 'bad-analysis-snapshot', 'fixture', 'v1', 'v1', 'SUCCEEDED',
            '62000000-0000-4000-8000-000000000002', '7a000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_assessment_analysis_fk');
SELECT pg_temp.expect_rejected('a global run cannot hold private inputs', $sql$
    INSERT INTO agent_runs (agent_role, request_id, model_id, prompt_version, agent_version, status, input_evidence_id)
    VALUES ('RESEARCH', 'bad-global-input', 'fixture', 'v1', 'v1', 'SUCCEEDED', '40000000-0000-4000-8000-000000000001')
$sql$, 'agent_runs_private_inputs_have_owner');
-- Another assessment of the SAME subscription isolates snapshot binding from subscription binding.
INSERT INTO value_assessments (id, user_id, subscription_id, level, evidence_quality, usage_missing, policy_version)
VALUES ('7a000000-0000-4000-8000-000000000003', '00000000-0000-4000-8000-000000000001',
        '30000000-0000-4000-8000-000000000001', 'HIGH', 'PARTIAL', true, 'fixture-v2');
INSERT INTO agent_runs (id, user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, subscription_id, assessment_id)
VALUES ('c0000000-0000-4000-8000-000000000010', '00000000-0000-4000-8000-000000000001', 'RECOMMENDATION',
        'other-assessment-same-subscription', 'fixture', 'v1', 'v1', 'SUCCEEDED',
        '30000000-0000-4000-8000-000000000001', '7a000000-0000-4000-8000-000000000003');
SELECT pg_temp.expect_rejected('a recommendation cannot cite a run using a different assessment', $sql$
    INSERT INTO recommendations (user_id, subscription_id, assessment_id, agent_run_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001',
            '7a000000-0000-4000-8000-000000000001', 'c0000000-0000-4000-8000-000000000010', 'REVIEW', 'x')
$sql$, 'recommendations_agent_assessment_fk');
SELECT pg_temp.expect_rejected('a recommendation cannot cite another user''s producing run', $sql$
    INSERT INTO recommendations (user_id, agent_run_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000002', 'c0000000-0000-4000-8000-000000000004', 'REVIEW', 'x')
$sql$, 'recommendations_agent_owner_fk');
SELECT pg_temp.expect_rejected('a discovery candidate cannot cite another user''s producing run', $sql$
    INSERT INTO discovery_candidates (user_id, evidence_id, agent_run_id, proposed_fields_json, quality, extraction_version)
    VALUES ('00000000-0000-4000-8000-000000000002', '40000000-0000-4000-8000-000000000003',
            'c0000000-0000-4000-8000-000000000001', '{}', 'PARTIAL', 'fixture-v1')
$sql$, 'candidates_agent_owner_fk');
SELECT pg_temp.expect_rejected('discovery producing run must use the stated evidence', $sql$
    INSERT INTO discovery_candidates (user_id, evidence_id, agent_run_id, proposed_fields_json, quality, extraction_version)
    VALUES ('00000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000002',
            'c0000000-0000-4000-8000-000000000001', '{}', 'PARTIAL', 'fixture-v1')
$sql$, 'candidates_agent_evidence_fk');
SELECT pg_temp.expect_rejected('abstention requires a reason', $sql$
    INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status)
    VALUES ('00000000-0000-4000-8000-000000000001', 'DISCOVERY', 'missing-abstention-reason', 'fixture', 'v1', 'v1', 'ABSTAINED')
$sql$, 'agent_runs_abstention_consistent');
INSERT INTO agent_runs (user_id, agent_role, request_id, model_id, prompt_version, agent_version, status, abstention_reason)
VALUES ('00000000-0000-4000-8000-000000000001', 'DISCOVERY', 'valid-abstention', 'fixture', 'v1', 'v1', 'ABSTAINED', 'INSUFFICIENT_EVIDENCE');

SELECT pg_temp.expect_rejected('duplicate outbox producer keys are rejected', $sql$
    INSERT INTO outbox_events (idempotency_key, event_type, aggregate_id, payload)
    VALUES ('synthetic-fixture-created-001', 'SyntheticFixtureCreated', '30000000-0000-4000-8000-000000000001', '{}')
$sql$, 'outbox_idempotency_key_unique');
SELECT pg_temp.expect_rejected('outbox payload versions must be positive', $sql$
    INSERT INTO outbox_events (idempotency_key, event_type, aggregate_id, payload, payload_version)
    VALUES ('invalid-version', 'EvidenceReceived', '40000000-0000-4000-8000-000000000001', '{}', 0)
$sql$, 'outbox_payload_version_positive');

DO $$ BEGIN
    IF (SELECT observed_seconds FROM usage_daily WHERE id = '50000000-0000-4000-8000-000000000002') IS DISTINCT FROM 0
       OR (SELECT observed_seconds FROM usage_daily WHERE id = '50000000-0000-4000-8000-000000000003') IS NOT NULL THEN
        RAISE EXCEPTION 'FAIL: unknown and measured-zero usage must stay distinct';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM discovery_candidates
                   WHERE id = 'e2000000-0000-4000-8000-000000000002'
                     AND review_status = 'PENDING_USER_REVIEW' AND subscription_id IS NULL) THEN
        RAISE EXCEPTION 'FAIL: unconfirmed discovery must remain a proposal';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM research_findings
                   WHERE id = '91000000-0000-4000-8000-000000000002'
                     AND status = 'PENDING_VERIFICATION' AND verified_at IS NULL) THEN
        RAISE EXCEPTION 'FAIL: unverified research must remain a proposal';
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM action_approvals a
        JOIN recommendations r ON (r.user_id, r.id) = (a.user_id, a.recommendation_id)
        JOIN agent_runs g ON (g.user_id, g.id) = (r.user_id, r.agent_run_id)
        JOIN value_assessments v ON (v.user_id, v.id) = (g.user_id, g.assessment_id)
        JOIN analysis_runs n ON (n.user_id, n.id) = (g.user_id, g.analysis_run_id)
        WHERE a.id = 'b0000000-0000-4000-8000-000000000002'
          AND g.agent_role = 'RECOMMENDATION' AND g.status = 'SUCCEEDED'
          AND g.agent_version = 'recommendation-agent-fixture-v1'
          AND g.input_ref IS NOT NULL AND g.output_ref IS NOT NULL
    ) THEN
        RAISE EXCEPTION 'FAIL: approval must trace through recommendation, producing run and inputs';
    END IF;
    RAISE NOTICE 'PASS: usage, proposal states and approval-to-agent-to-input traceability';
END $$;

ROLLBACK;
