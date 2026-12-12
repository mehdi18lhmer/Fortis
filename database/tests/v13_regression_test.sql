-- Regression checks for V13. Run after fresh migrations and synthetic seeds.
-- Everything rolls back, leaving the disposable test database unchanged.
BEGIN;

CREATE FUNCTION pg_temp.expect_rejected(label TEXT, statement TEXT, expected_constraint TEXT DEFAULT NULL)
RETURNS void AS $$
DECLARE rejected_by TEXT;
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

INSERT INTO outbox_events (id, idempotency_key, event_type, aggregate_id, payload, user_id)
VALUES
 ('d2000000-0000-4000-8000-000000000001','v13-wrong-owner','REMINDER_DUE',
  'a1000000-0000-4000-8000-000000000001','{"reminderId":"a1000000-0000-4000-8000-000000000001"}',
  '00000000-0000-4000-8000-000000000002'),
 ('d2000000-0000-4000-8000-000000000002','v13-wrong-aggregate','REMINDER_DUE',
  'a1000000-0000-4000-8000-000000000099','{"reminderId":"a1000000-0000-4000-8000-000000000099"}',
  '00000000-0000-4000-8000-000000000001'),
 ('d2000000-0000-4000-8000-000000000003','v13-valid-reminder','REMINDER_DUE',
  'a1000000-0000-4000-8000-000000000001','{"reminderId":"a1000000-0000-4000-8000-000000000001"}',
  '00000000-0000-4000-8000-000000000001');

SELECT pg_temp.expect_rejected('V13 rejects another user''s reminder event', $sql$
 UPDATE reminders SET outbox_event_id='d2000000-0000-4000-8000-000000000001'
  WHERE id='a1000000-0000-4000-8000-000000000001'
$sql$);
SELECT pg_temp.expect_rejected('V13 rejects a same-owner event for another aggregate', $sql$
 UPDATE reminders SET outbox_event_id='d2000000-0000-4000-8000-000000000002'
  WHERE id='a1000000-0000-4000-8000-000000000001'
$sql$);
UPDATE reminders SET outbox_event_id='d2000000-0000-4000-8000-000000000003'
 WHERE id='a1000000-0000-4000-8000-000000000001';
UPDATE reminders SET outbox_event_id=NULL WHERE id='a1000000-0000-4000-8000-000000000001';

-- A content deletion must clear the message pointer in the same transaction.
DO $$ BEGIN
    BEGIN
        DELETE FROM chat_message_contents
         WHERE message_id='f1000000-0000-4000-8000-000000000001';
        SET CONSTRAINTS deleted_chat_content_clears_reference IMMEDIATE;
        RAISE EXCEPTION 'FAIL: deleting referenced chat content was accepted';
    EXCEPTION WHEN check_violation THEN
        RAISE NOTICE 'PASS: deleting referenced chat content is rejected';
    END;
END $$;
SET CONSTRAINTS deleted_chat_content_clears_reference DEFERRED;
UPDATE chat_messages SET content_ref=NULL, content_purged_at=now()
 WHERE id='f1000000-0000-4000-8000-000000000001';
DELETE FROM chat_message_contents WHERE message_id='f1000000-0000-4000-8000-000000000001';
DO $$ BEGIN
    IF EXISTS (SELECT 1 FROM chat_message_contents WHERE message_id='f1000000-0000-4000-8000-000000000001')
       OR NOT EXISTS (SELECT 1 FROM chat_messages WHERE id='f1000000-0000-4000-8000-000000000001'
                      AND content_ref IS NULL AND content_purged_at IS NOT NULL) THEN
        RAISE EXCEPTION 'FAIL: chat content purge did not preserve a valid message tombstone';
    END IF;
    RAISE NOTICE 'PASS: chat content can be removed after its message reference is cleared';
END $$;

ROLLBACK;
