-- Constraint tests: each block tries to insert BAD data and must be rejected by the database.
-- Run after the migrations and seeds/test_data.sql:
--   psql -v ON_ERROR_STOP=1 -f database/tests/constraints_test.sql
-- Everything runs in one transaction that is rolled back, so the database is left unchanged.
-- Prints "PASS: ..." for each rule; stops with an error if a bad row is accepted.

BEGIN;

CREATE FUNCTION pg_temp.expect_rejected(
    label TEXT, statement TEXT, expected_constraint TEXT DEFAULT NULL
) RETURNS void AS $$
DECLARE
    rejected_by TEXT;
BEGIN
    BEGIN
        EXECUTE statement;
    EXCEPTION
        WHEN check_violation OR foreign_key_violation OR unique_violation OR not_null_violation THEN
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

-- Consent (V10): one ACTIVE consent per user, source and purpose; scope is a JSON object.
SELECT pg_temp.expect_rejected('a second active consent for the same source and purpose', $sql$
    INSERT INTO consents (user_id, source_type, purpose, scope_json, policy_version)
    VALUES ('00000000-0000-4000-8000-000000000001', 'EMAIL_RECEIPT', 'DISCOVERY', '{}', 'synthetic-policy-v1')
$sql$, 'consents_one_active_idx');
SELECT pg_temp.expect_rejected('consent scope must be a JSON object', $sql$
    INSERT INTO consents (user_id, source_type, purpose, scope_json, policy_version)
    VALUES ('00000000-0000-4000-8000-000000000001', 'DOCUMENT_UPLOAD', 'DISCOVERY', '[]', 'synthetic-policy-v1')
$sql$, 'consents_scope_object');

-- Ownership: one user's row can never point at another user's row.
SELECT pg_temp.expect_rejected('evidence cannot point at another user''s subscription', $sql$
    INSERT INTO evidence (user_id, subscription_id, source_type, event_type, captured_at, evidence_ref)
    VALUES ('00000000-0000-4000-8000-000000000002', '30000000-0000-4000-8000-000000000001',
            'PASTED_TEXT', 'OTHER', now(), 'x')
$sql$);
SELECT pg_temp.expect_rejected('value assessment cannot use another subscription''s questionnaire', $sql$
    INSERT INTO value_assessments (user_id, subscription_id, questionnaire_response_id, level, evidence_quality, usage_missing, policy_version)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000002',
            '61000000-0000-4000-8000-000000000001', 'LOW', 'PARTIAL', false, 'value-v1')
$sql$);
SELECT pg_temp.expect_rejected('recommendation cannot use another user''s assessment', $sql$
    INSERT INTO recommendations (user_id, subscription_id, assessment_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000002', '30000000-0000-4000-8000-000000000003',
            '7a000000-0000-4000-8000-000000000001', 'KEEP', 'x')
$sql$);
SELECT pg_temp.expect_rejected('chat message cannot go into another user''s session', $sql$
    INSERT INTO chat_messages (user_id, session_id, role, content_ref)
    VALUES ('00000000-0000-4000-8000-000000000002', 'f0000000-0000-4000-8000-000000000001', 'USER', 'chat-message-content:cross-user')
$sql$);

-- Duplicates are stopped by the database itself.
SELECT pg_temp.expect_rejected('same idempotency key twice for one user', $sql$
    INSERT INTO evidence (user_id, source_type, idempotency_key, event_type, captured_at, evidence_ref)
    VALUES ('00000000-0000-4000-8000-000000000001', 'PASTED_TEXT', 'synthetic-app-key-001', 'OTHER', now(), 'x')
$sql$);
SELECT pg_temp.expect_rejected('same Gmail message twice on one connection', $sql$
    INSERT INTO email_message_refs (user_id, connection_id, provider_message_id)
    VALUES ('00000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'synthetic:msg-001')
$sql$);
SELECT pg_temp.expect_rejected('same reminder twice', $sql$
    INSERT INTO reminders (user_id, subscription_id, kind, target_date, lead_days, due_at)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001',
            'RENEWAL', '2026-12-15', 3, now())
$sql$);
SELECT pg_temp.expect_rejected('same analysis request twice', $sql$
    INSERT INTO analysis_runs (user_id, request_id, as_of, time_zone)
    VALUES ('00000000-0000-4000-8000-000000000001', 'synthetic-analysis-001', now(), 'UTC')
$sql$);

-- Business rules from ARCHITECTURE.md.
SELECT pg_temp.expect_rejected('a community post cannot be a price fact', $sql$
    INSERT INTO research_findings (provider, country, claim_type, claimed_amount, currency, billing_cycle,
                                   source_url, source_domain, source_kind, retrieved_at, expires_at)
    VALUES ('x', 'MA', 'PLAN_PRICE', 10, 'MAD', 'MONTHLY', 'https://forum.example/t', 'forum.example',
            'COMMUNITY', now(), now() + interval '1 day')
$sql$);
SELECT pg_temp.expect_rejected('a price fact needs an amount, currency and cycle', $sql$
    INSERT INTO research_findings (provider, country, claim_type, source_url, source_domain, source_kind, retrieved_at, expires_at)
    VALUES ('x', 'MA', 'PLAN_PRICE', 'https://x.example', 'x.example', 'OFFICIAL_PROVIDER', now(), now() + interval '1 day')
$sql$);
SELECT pg_temp.expect_rejected('a finding needs a real http(s) source', $sql$
    INSERT INTO research_findings (provider, country, claim_type, source_url, source_domain, source_kind, retrieved_at, expires_at)
    VALUES ('x', 'MA', 'TAX_TERMS', 'model memory', 'none', 'OFFICIAL_TAX', now(), now() + interval '1 day')
$sql$);
SELECT pg_temp.expect_rejected('a confirmed discovery must point to the subscription it created', $sql$
    INSERT INTO discovery_candidates (user_id, evidence_id, proposed_fields_json, quality, extraction_version, review_status, reviewed_at)
    VALUES ('00000000-0000-4000-8000-000000000001', '40000000-0000-4000-8000-000000000001', '{}', 'COMPLETE', 'v1', 'CONFIRMED', now())
$sql$);
SELECT pg_temp.expect_rejected('value level must be one of the 4 policy levels', $sql$
    INSERT INTO value_assessments (user_id, subscription_id, level, evidence_quality, usage_missing, policy_version)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001', 'MODERATE_VALUE_USAGE', 'PARTIAL', false, 'v1')
$sql$);
SELECT pg_temp.expect_rejected('a recommendation can never be an automatic cancellation', $sql$
    INSERT INTO recommendations (user_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000001', 'CANCEL_NOW', 'x')
$sql$);
SELECT pg_temp.expect_rejected('an LLM-written recommendation must record its prompt version', $sql$
    INSERT INTO recommendations (user_id, action, explanation, model_version)
    VALUES ('00000000-0000-4000-8000-000000000001', 'KEEP', 'x', 'openai/gpt-oss-120b')
$sql$);
SELECT pg_temp.expect_rejected('money cannot be negative', $sql$
    INSERT INTO subscription_charges (user_id, subscription_id, amount, currency, charged_at)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001', -1, 'MAD', '2026-11-01')
$sql$);
SELECT pg_temp.expect_rejected('a questionnaire score must be 1 to 5', $sql$
    INSERT INTO questionnaire_responses (user_id, subscription_id, importance, questionnaire_version)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001', 9, 'v1')
$sql$);

-- The neural-network tables are gone (ADR 0004).
DO $$
BEGIN
    IF to_regclass('subscription_features') IS NOT NULL OR to_regclass('classification_predictions') IS NOT NULL THEN
        RAISE EXCEPTION 'FAIL: MLP tables still exist';
    END IF;
    RAISE NOTICE 'PASS: MLP tables do not exist';
END $$;

-- Regression fixtures: two connections for Alice and a private agent run for Bilal.
INSERT INTO connections (id, user_id, provider, status) VALUES
('12000000-0000-4000-8000-000000000003', '00000000-0000-4000-8000-000000000001', 'regression-second-inbox', 'ACTIVE');
INSERT INTO email_scan_runs (id, user_id, connection_id, trigger, status) VALUES
('e0000000-0000-4000-8000-000000000002', '00000000-0000-4000-8000-000000000002', '12000000-0000-4000-8000-000000000002', 'MANUAL', 'COMPLETED');
INSERT INTO agent_runs (id, user_id, agent_role, request_id, model_id, prompt_version, agent_version, status) VALUES
('c0000000-0000-4000-8000-000000000099', '00000000-0000-4000-8000-000000000002', 'CHATBOT', 'regression-bilal-chat', 'fixture-model', 'fixture-v1', 'fixture-v1', 'SUCCEEDED');

SELECT pg_temp.expect_rejected('message cannot use another user''s scan', $sql$
    INSERT INTO email_message_refs (user_id, connection_id, scan_run_id, provider_message_id)
    VALUES ('00000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001',
            'e0000000-0000-4000-8000-000000000002', 'regression-cross-user-scan')
$sql$, NULL);
SELECT pg_temp.expect_rejected('message cannot use a scan of another connection', $sql$
    INSERT INTO email_message_refs (user_id, connection_id, scan_run_id, provider_message_id)
    VALUES ('00000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000003',
            'e0000000-0000-4000-8000-000000000001', 'regression-cross-connection-scan')
$sql$, NULL);

-- V11: active Gmail work is bound to a live, owned EMAIL_RECEIPT/DISCOVERY consent.
SELECT pg_temp.expect_rejected('active Gmail connection must name its discovery consent', $sql$
    INSERT INTO connections (id,user_id,provider,status)
    VALUES ('12000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001','GMAIL','ACTIVE')
$sql$, NULL);
INSERT INTO connections (id,user_id,provider,status,consent_id) VALUES
('12000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001','GMAIL','ACTIVE','11000000-0000-4000-8000-000000000002');
INSERT INTO email_scan_runs (id,user_id,connection_id,consent_id,trigger,status) VALUES
('e0000000-0000-4000-8000-000000000004','00000000-0000-4000-8000-000000000001',
 '12000000-0000-4000-8000-000000000004','11000000-0000-4000-8000-000000000002','MANUAL','RUNNING');
UPDATE consents SET revoked_at=now() WHERE id='11000000-0000-4000-8000-000000000002';
DO $$ BEGIN
    IF (SELECT status FROM connections WHERE id='12000000-0000-4000-8000-000000000004') <> 'REVOKED'
       OR (SELECT status FROM email_scan_runs WHERE id='e0000000-0000-4000-8000-000000000004') <> 'CANCELLED' THEN
        RAISE EXCEPTION 'FAIL: consent revocation did not disable Gmail and cancel its running scan';
    END IF;
    RAISE NOTICE 'PASS: consent revocation disables Gmail and cancels its running scan';
END $$;
SELECT pg_temp.expect_rejected('a revoked Gmail consent cannot start another scan', $sql$
    INSERT INTO email_scan_runs (user_id,connection_id,consent_id,trigger,status)
    VALUES ('00000000-0000-4000-8000-000000000001','12000000-0000-4000-8000-000000000004',
            '11000000-0000-4000-8000-000000000002','MANUAL','RUNNING')
$sql$, NULL);

-- V12: canonical storage and unique identity treat email capitalization/spacing consistently.
SELECT pg_temp.expect_rejected('email address is unique without regard to case or surrounding spaces', $sql$
    INSERT INTO users (email) VALUES ('  SYNTHETIC.ALICE@EXAMPLE.TEST  ')
$sql$, 'users_email_ci_unique_idx');
DO $$
DECLARE previous timestamptz; changed timestamptz; noop timestamptz;
BEGIN
    SELECT updated_at INTO previous FROM subscriptions WHERE id='30000000-0000-4000-8000-000000000001';
    UPDATE subscriptions SET plan='timestamp-check'
     WHERE id='30000000-0000-4000-8000-000000000001';
    SELECT updated_at INTO changed FROM subscriptions WHERE id='30000000-0000-4000-8000-000000000001';
    UPDATE subscriptions SET plan='timestamp-check', updated_at=now()
     WHERE id='30000000-0000-4000-8000-000000000001';
    SELECT updated_at INTO noop FROM subscriptions WHERE id='30000000-0000-4000-8000-000000000001';
    IF changed <= previous OR noop <> changed THEN
        RAISE EXCEPTION 'FAIL: updated_at trigger did not distinguish a change from a no-op';
    END IF;
    RAISE NOTICE 'PASS: updated_at changes for data changes and stays fixed for no-op updates';
END $$;
SELECT pg_temp.expect_rejected('chat source citation cannot be duplicated on one message', $sql$
    INSERT INTO chat_message_sources (user_id,message_id,assessment_id)
    VALUES ('00000000-0000-4000-8000-000000000001','f1000000-0000-4000-8000-000000000002',
            '7a000000-0000-4000-8000-000000000001')
$sql$, 'chat_sources_assessment_once_idx');
SELECT pg_temp.expect_rejected('chat message cannot cite another user''s agent run', $sql$
    INSERT INTO chat_messages (user_id, session_id, role, content_ref, agent_run_id)
    VALUES ('00000000-0000-4000-8000-000000000001', 'f0000000-0000-4000-8000-000000000001',
            'ASSISTANT', 'chat-message-content:cross-user-run', 'c0000000-0000-4000-8000-000000000099')
$sql$, 'chat_messages_agent_run_fk');
SELECT pg_temp.expect_rejected('NULL subscription cannot bypass assessment ownership', $sql$
    INSERT INTO recommendations (user_id, assessment_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000002', '7a000000-0000-4000-8000-000000000001', 'REVIEW', 'x')
$sql$, 'recommendations_assessment_user_fk');
SELECT pg_temp.expect_rejected('NULL subscription cannot bypass assessment existence', $sql$
    INSERT INTO recommendations (user_id, assessment_id, action, explanation)
    VALUES ('00000000-0000-4000-8000-000000000001', '7a000000-0000-4000-8000-000000000099', 'REVIEW', 'x')
$sql$, 'recommendations_assessment_user_fk');
SELECT pg_temp.expect_rejected('one message cannot create duplicate discovery candidates', $sql$
    INSERT INTO discovery_candidates (user_id, message_ref_id, proposed_fields_json, quality, extraction_version)
    VALUES ('00000000-0000-4000-8000-000000000001', 'e1000000-0000-4000-8000-000000000001', '{}', 'PARTIAL', 'fixture-v1')
$sql$, 'candidates_one_per_message_idx');

-- PostgreSQL NUMERIC treats NaN as greater than every finite number: >= 0 alone allows it.
SELECT pg_temp.expect_rejected('subscription money cannot be NaN', $sql$
    INSERT INTO subscriptions (user_id, merchant_id, amount, currency)
    VALUES ('00000000-0000-4000-8000-000000000001', '20000000-0000-4000-8000-000000000001', 'NaN', 'MAD')
$sql$, 'subscriptions_amount_nonnegative');
SELECT pg_temp.expect_rejected('charge money cannot be NaN', $sql$
    INSERT INTO subscription_charges (user_id, subscription_id, amount, currency, charged_at)
    VALUES ('00000000-0000-4000-8000-000000000001', '30000000-0000-4000-8000-000000000001', 'NaN', 'MAD', '2026-11-01')
$sql$, 'charges_amount_nonnegative');
SELECT pg_temp.expect_rejected('research price cannot be NaN', $sql$
    INSERT INTO research_findings (provider, country, claim_type, claimed_amount, currency, billing_cycle,
                                   source_url, source_domain, source_kind, retrieved_at, expires_at)
    VALUES ('fixture', 'MA', 'PLAN_PRICE', 'NaN', 'MAD', 'MONTHLY', 'https://fixture.example/pricing',
            'fixture.example', 'OFFICIAL_PROVIDER', now(), now() + interval '1 day')
$sql$, 'findings_amount_nonnegative');

-- Positive paths must still work: optional links and equal client keys across users.
INSERT INTO recommendations (user_id, assessment_id, action, explanation)
VALUES ('00000000-0000-4000-8000-000000000001', '7a000000-0000-4000-8000-000000000001', 'REVIEW', 'Same owner, optional subscription');
INSERT INTO evidence (user_id, source_type, idempotency_key, event_type, captured_at, evidence_ref)
VALUES ('00000000-0000-4000-8000-000000000002', 'PASTED_TEXT', 'synthetic-app-key-001', 'OTHER', now(), 'fixture://other-user');
INSERT INTO email_message_refs (user_id, connection_id, provider_message_id)
VALUES ('00000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000003', 'synthetic:msg-001');
INSERT INTO chat_messages (id,user_id,session_id,role,content_ref)
VALUES ('f1000000-0000-4000-8000-000000000099','00000000-0000-4000-8000-000000000001',
        'f0000000-0000-4000-8000-000000000001','USER','chat_message_contents:f1000000-0000-4000-8000-000000000099');
INSERT INTO chat_message_contents (user_id, message_id, content, retention_until)
VALUES ('00000000-0000-4000-8000-000000000001','f1000000-0000-4000-8000-000000000099',
        'No agent run needed', now() + INTERVAL '90 days');

-- Deletion regressions. Each savepoint restores the fixtures for the next test.
SAVEPOINT deletion_case;
DELETE FROM evidence WHERE id = '40000000-0000-4000-8000-000000000004';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM evidence_texts WHERE evidence_id = '40000000-0000-4000-8000-000000000004')
       OR EXISTS (SELECT 1 FROM discovery_candidates WHERE id = 'e2000000-0000-4000-8000-000000000002') THEN
        RAISE EXCEPTION 'FAIL: evidence deletion must remove its text and discovery candidate';
    END IF;
    RAISE NOTICE 'PASS: evidence and its dependent discovery data can be deleted';
END $$;
ROLLBACK TO SAVEPOINT deletion_case;

DELETE FROM email_message_refs WHERE id = 'e1000000-0000-4000-8000-000000000001';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM discovery_candidates WHERE id = 'e2000000-0000-4000-8000-000000000001') THEN
        RAISE EXCEPTION 'FAIL: message deletion must remove its discovery candidate';
    END IF;
    RAISE NOTICE 'PASS: message and its dependent discovery candidate can be deleted';
END $$;
ROLLBACK TO SAVEPOINT deletion_case;

DELETE FROM subscriptions WHERE id = '30000000-0000-4000-8000-000000000001';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM discovery_candidates WHERE id = 'e2000000-0000-4000-8000-000000000001') THEN
        RAISE EXCEPTION 'FAIL: subscription deletion must remove its confirmed discovery candidate';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM recommendations
                   WHERE id = '80000000-0000-4000-8000-000000000001'
                     AND subscription_id IS NULL AND assessment_id IS NULL) THEN
        RAISE EXCEPTION 'FAIL: historical recommendation must remain with cleared links';
    END IF;
    RAISE NOTICE 'PASS: subscription deletion removes candidates and clears recommendation links';
END $$;
ROLLBACK TO SAVEPOINT deletion_case;

DELETE FROM email_scan_runs WHERE id = 'e0000000-0000-4000-8000-000000000001';
DELETE FROM agent_runs WHERE id = 'c0000000-0000-4000-8000-000000000003';
DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM email_message_refs
                   WHERE id = 'e1000000-0000-4000-8000-000000000001'
                     AND scan_run_id IS NULL AND user_id IS NOT NULL AND connection_id IS NOT NULL)
       OR NOT EXISTS (SELECT 1 FROM chat_messages
                       WHERE id = 'f1000000-0000-4000-8000-000000000002'
                         AND agent_run_id IS NULL AND user_id IS NOT NULL) THEN
        RAISE EXCEPTION 'FAIL: deleting audit runs must only clear the optional run ids';
    END IF;
    RAISE NOTICE 'PASS: optional audit links clear without deleting messages or their ownership';
END $$;
ROLLBACK TO SAVEPOINT deletion_case;

DELETE FROM connections WHERE id = '12000000-0000-4000-8000-000000000001';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM email_message_refs WHERE connection_id = '12000000-0000-4000-8000-000000000001')
       OR EXISTS (SELECT 1 FROM discovery_candidates WHERE id = 'e2000000-0000-4000-8000-000000000001') THEN
        RAISE EXCEPTION 'FAIL: connection deletion must remove its inbox metadata and discovery candidates';
    END IF;
    RAISE NOTICE 'PASS: connection and dependent discovery data can be deleted';
END $$;
ROLLBACK TO SAVEPOINT deletion_case;

DELETE FROM users WHERE id = '00000000-0000-4000-8000-000000000001';
DO $$
DECLARE
    owned_table RECORD;
    has_rows BOOLEAN;
BEGIN
    FOR owned_table IN
        SELECT table_name FROM information_schema.columns
        WHERE table_schema = 'public' AND column_name = 'user_id'
    LOOP
        EXECUTE format('SELECT EXISTS (SELECT 1 FROM %I WHERE user_id = $1)', owned_table.table_name)
            INTO has_rows USING '00000000-0000-4000-8000-000000000001'::UUID;
        IF has_rows THEN
            RAISE EXCEPTION 'FAIL: account deletion left private rows in %', owned_table.table_name;
        END IF;
    END LOOP;
    IF NOT EXISTS (SELECT 1 FROM users WHERE id = '00000000-0000-4000-8000-000000000002')
       OR NOT EXISTS (SELECT 1 FROM subscriptions WHERE id = '30000000-0000-4000-8000-000000000003')
       OR NOT EXISTS (SELECT 1 FROM agent_runs WHERE id = 'c0000000-0000-4000-8000-000000000002') THEN
        RAISE EXCEPTION 'FAIL: account deletion affected another user or shared research';
    END IF;
    RAISE NOTICE 'PASS: account deletion removes owned rows and preserves other users and shared research';
END $$;

-- A Microsoft grant must never authorize a Gmail connection.
DO $$ DECLARE owner UUID; grant_id UUID;
BEGIN
    INSERT INTO users(identity_ref) VALUES ('mailbox-scope-regression') RETURNING id INTO owner;
    INSERT INTO consents(user_id,source_type,purpose,scope_json,policy_version)
      VALUES(owner,'EMAIL_RECEIPT','DISCOVERY','{"provider":"OUTLOOK"}','consent-v1-draft') RETURNING id INTO grant_id;
    PERFORM pg_temp.expect_rejected('Outlook consent cannot authorize Gmail',
      format('INSERT INTO connections(user_id,provider,status,consent_id) VALUES (%L,''GMAIL'',''ACTIVE'',%L)',owner,grant_id));
END $$;

ROLLBACK;
