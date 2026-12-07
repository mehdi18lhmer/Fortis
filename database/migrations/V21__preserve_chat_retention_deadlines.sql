-- V11's chat-content backfill used GREATEST(message.created_at, ...), which could extend
-- a session deadline that preceded message creation. Recover the strictest remaining deadline
-- from the session/content rows; content already beyond that deadline is purged immediately.

UPDATE chat_messages m
   SET content_ref = NULL,
       content_purged_at = COALESCE(m.content_purged_at, clock_timestamp())
  FROM chat_message_contents c, chat_sessions s
 WHERE c.user_id = m.user_id AND c.message_id = m.id
   AND s.user_id = m.user_id AND s.id = m.session_id
   AND s.retention_until < m.created_at;

DELETE FROM chat_message_contents c
 USING chat_messages m, chat_sessions s
 WHERE m.user_id = c.user_id AND m.id = c.message_id
   AND s.user_id = m.user_id AND s.id = m.session_id
   AND s.retention_until < m.created_at;

UPDATE chat_message_contents c
   SET retention_until = LEAST(c.retention_until, s.retention_until)
  FROM chat_messages m
  JOIN chat_sessions s ON s.user_id = m.user_id AND s.id = m.session_id
 WHERE c.user_id = m.user_id AND c.message_id = m.id
   AND s.retention_until >= m.created_at
   AND c.retention_until > s.retention_until;

-- A reminder may reference only its own user-owned delivery event. The old single-column
-- FK permitted a corrupted reference to suppress unrelated work during cancellation.
ALTER TABLE outbox_events ADD CONSTRAINT outbox_user_id_id_unique UNIQUE (user_id, id);
ALTER TABLE reminders DROP CONSTRAINT reminders_outbox_fk;
ALTER TABLE reminders ADD CONSTRAINT reminders_outbox_owner_fk
    FOREIGN KEY (user_id, outbox_event_id) REFERENCES outbox_events(user_id, id)
    ON DELETE SET NULL (outbox_event_id);

DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM reminders r JOIN outbox_events o ON o.id=r.outbox_event_id
         WHERE o.user_id IS DISTINCT FROM r.user_id OR o.aggregate_id IS DISTINCT FROM r.id
            OR o.event_type <> 'REMINDER_DUE'
    ) THEN
        RAISE EXCEPTION 'V13 blocked: reconcile reminder links that do not point to their owned delivery event';
    END IF;
END $$;

CREATE FUNCTION fortis_check_reminder_outbox_link() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.outbox_event_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM outbox_events o
         WHERE o.id=NEW.outbox_event_id AND o.user_id=NEW.user_id
           AND o.aggregate_id=NEW.id AND o.event_type='REMINDER_DUE'
    ) THEN
        RAISE EXCEPTION 'Reminder must link its own user-owned delivery event' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER reminders_outbox_link_valid
    BEFORE INSERT OR UPDATE OF user_id, outbox_event_id ON reminders
    FOR EACH ROW EXECUTE FUNCTION fortis_check_reminder_outbox_link();


UPDATE chat_messages SET content=NULL WHERE content_ref IS NULL AND content_purged_at IS NOT NULL;
