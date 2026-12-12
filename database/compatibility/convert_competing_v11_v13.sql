-- Applied transactionally by com.fortis.database.LegacyMigrationCompatibility.
-- This file is intentionally not in Flyway's migration location. Every statement is
-- separated by a dedicated marker so PostgreSQL dollar-quoted bodies stay intact.

DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM outbox_events
         WHERE payload ? 'userId' AND payload ? 'user_id'
           AND payload->>'userId' IS DISTINCT FROM payload->>'user_id'
    ) THEN
        RAISE EXCEPTION 'Legacy conversion blocked: conflicting outbox userId/user_id aliases; reconcile these rows first';
    END IF;
    IF EXISTS (
        SELECT 1 FROM outbox_events o
         WHERE o.user_id IS NOT NULL
           AND COALESCE(o.payload->>'userId',o.payload->>'user_id') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
           AND o.user_id IS DISTINCT FROM COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID
    ) THEN
        RAISE EXCEPTION 'Legacy conversion blocked: outbox owner column conflicts with payload owner; reconcile these rows first';
    END IF;
    IF EXISTS (
        SELECT 1 FROM connections c
        LEFT JOIN consents co ON co.user_id=c.user_id AND co.id=c.consent_id
         WHERE c.provider='GMAIL' AND c.status='ACTIVE'
           AND (co.id IS NULL OR co.source_type <> 'EMAIL_RECEIPT' OR co.purpose <> 'DISCOVERY'
                OR COALESCE(co.scope_json->>'provider','GMAIL') <> 'GMAIL' OR co.revoked_at IS NOT NULL)
    ) THEN
        RAISE EXCEPTION 'Legacy conversion blocked: active Gmail connection has no matching active Gmail discovery consent';
    END IF;
    IF EXISTS (
        SELECT 1 FROM usage_daily
         WHERE event_id IS NOT NULL
         GROUP BY user_id,event_id HAVING count(*) > 1
    ) THEN
        RAISE EXCEPTION 'Legacy conversion blocked: usage event IDs repeat across a user''s devices; reconcile duplicates without deleting rows';
    END IF;
    IF EXISTS (
        SELECT 1 FROM chat_messages m
        LEFT JOIN chat_message_contents c ON c.user_id=m.user_id AND c.message_id=m.id
         WHERE m.content_ref IS NOT NULL
           AND (m.content_ref <> 'chat_message_contents:' || m.id::TEXT OR c.message_id IS NULL)
    ) THEN
        RAISE EXCEPTION 'Legacy conversion blocked: chat content reference does not resolve to its owned content row';
    END IF;
END $$;
-- @statement

ALTER TABLE chat_messages ADD COLUMN content TEXT;
ALTER TABLE chat_messages ADD CONSTRAINT chat_messages_content_length
    CHECK (content IS NULL OR char_length(content) <= 8000);
-- Restore the compatibility copy from the retained authoritative content table. The trigger
-- below keeps later writes synchronized and never lengthens an existing content deadline.
UPDATE chat_messages m
   SET content=c.content
  FROM chat_message_contents c
 WHERE c.user_id=m.user_id AND c.message_id=m.id
   AND m.content_ref='chat_message_contents:' || m.id::TEXT
   AND m.content_purged_at IS NULL;
-- @statement

ALTER TABLE chat_sessions ALTER COLUMN retention_until
    SET DEFAULT (now() + INTERVAL '30 days');
-- @statement

-- Legacy V11 changed event identity from user-wide to device-scoped. Restore the current
-- canonical contract only after the preflight proved that no existing rows collide.
DROP INDEX usage_event_once_idx;
CREATE UNIQUE INDEX usage_event_once_idx ON usage_daily (user_id,event_id)
    WHERE event_id IS NOT NULL;
-- @statement

CREATE OR REPLACE FUNCTION fortis_check_gmail_connection_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.provider = 'GMAIL' AND NEW.status = 'ACTIVE' THEN
        IF NEW.revoked_at IS NOT NULL OR (NEW.expires_at IS NOT NULL AND NEW.expires_at <= now())
           OR NEW.consent_id IS NULL OR NOT EXISTS (
            SELECT 1 FROM consents co
            WHERE co.user_id = NEW.user_id AND co.id = NEW.consent_id
              AND co.source_type = 'EMAIL_RECEIPT' AND co.purpose = 'DISCOVERY'
              AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL' AND co.revoked_at IS NULL
        ) THEN
            RAISE EXCEPTION 'An active Gmail connection requires its active discovery consent' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
-- @statement

CREATE OR REPLACE FUNCTION fortis_assert_email_scan_authorized(
    p_user_id UUID, p_connection_id UUID, p_consent_id UUID
) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE provider_name TEXT;
BEGIN
    SELECT c.provider INTO provider_name
      FROM connections c WHERE c.user_id=p_user_id AND c.id=p_connection_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Email scan connection does not belong to user' USING ERRCODE='23503';
    END IF;
    IF provider_name <> 'GMAIL' THEN RETURN; END IF;
    IF p_consent_id IS NULL THEN
        RAISE EXCEPTION 'Gmail scan requires explicit discovery consent' USING ERRCODE='23514';
    END IF;
    PERFORM 1 FROM consents co
     WHERE co.user_id=p_user_id AND co.id=p_consent_id
       AND co.source_type='EMAIL_RECEIPT' AND co.purpose='DISCOVERY'
       AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL' AND co.revoked_at IS NULL
     FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Gmail scan requires active discovery consent' USING ERRCODE='23514';
    END IF;
    PERFORM 1 FROM connections c
     WHERE c.user_id=p_user_id AND c.id=p_connection_id AND c.provider='GMAIL'
       AND c.status='ACTIVE' AND c.revoked_at IS NULL
       AND (c.expires_at IS NULL OR c.expires_at > now()) AND c.consent_id=p_consent_id
     FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Gmail scan requires an active connection bound to that consent' USING ERRCODE='23514';
    END IF;
END $$;
-- @statement

UPDATE outbox_events o
   SET processed_at=COALESCE(o.processed_at,now()),
       error_status=COALESCE(o.error_status,'OWNER_DELETED')
 WHERE COALESCE(o.payload->>'userId',o.payload->>'user_id') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
   AND NOT EXISTS (
       SELECT 1 FROM users u
        WHERE u.id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID
   );
UPDATE outbox_events o
   SET user_id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID
 WHERE o.user_id IS NULL
   AND COALESCE(o.payload->>'userId',o.payload->>'user_id') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
   AND EXISTS (
       SELECT 1 FROM users u
        WHERE u.id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID
   );
-- @statement

CREATE OR REPLACE FUNCTION fortis_prepare_inline_chat_content() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.content IS NOT NULL THEN
        IF EXISTS (
            SELECT 1 FROM chat_sessions
             WHERE user_id=NEW.user_id AND id=NEW.session_id AND retention_until<NEW.created_at
        ) THEN
            NEW.content:=NULL;
            NEW.content_ref:=NULL;
            NEW.content_purged_at:=clock_timestamp();
        ELSE
            NEW.content_ref:='chat_message_contents:' || NEW.id::TEXT;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER chat_inline_reference BEFORE INSERT OR UPDATE OF content ON chat_messages
    FOR EACH ROW EXECUTE FUNCTION fortis_prepare_inline_chat_content();
CREATE OR REPLACE FUNCTION fortis_store_inline_chat_content() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.content IS NOT NULL THEN
        INSERT INTO chat_message_contents(user_id,message_id,content,retention_until,created_at)
        SELECT NEW.user_id,NEW.id,NEW.content,
               LEAST(s.retention_until,NEW.created_at+INTERVAL '30 days'),NEW.created_at
          FROM chat_sessions s WHERE s.user_id=NEW.user_id AND s.id=NEW.session_id
        ON CONFLICT(user_id,message_id) DO UPDATE
           SET content=EXCLUDED.content,
               retention_until=LEAST(chat_message_contents.retention_until,EXCLUDED.retention_until);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER chat_inline_content AFTER INSERT OR UPDATE OF content ON chat_messages
    FOR EACH ROW EXECUTE FUNCTION fortis_store_inline_chat_content();
UPDATE chat_messages SET content=NULL
 WHERE content_ref IS NULL AND content_purged_at IS NOT NULL;
-- @statement

DO $$ BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
         WHERE conrelid='chat_messages'::regclass AND conname='chat_messages_content_length'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_attribute
         WHERE attrelid='chat_messages'::regclass AND attname='content' AND NOT attisdropped
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_indexes
         WHERE schemaname=current_schema() AND indexname='usage_event_once_idx'
           AND indexdef LIKE '%(user_id, event_id)%'
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='chat_messages'::regclass AND tgname='chat_inline_reference' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='chat_messages'::regclass AND tgname='chat_inline_content' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='connections'::regclass AND tgname='gmail_connection_requires_active_consent' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='email_scan_runs'::regclass AND tgname='email_scan_requires_active_consent' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='email_message_refs'::regclass AND tgname='email_message_requires_authorized_scan' AND NOT tgisinternal
    ) OR NOT EXISTS (
        SELECT 1 FROM pg_trigger
         WHERE tgrelid='reminders'::regclass AND tgname='reminders_outbox_link_valid' AND NOT tgisinternal
    ) THEN
        RAISE EXCEPTION 'Legacy conversion verification failed: expected V19-V21 schema objects are missing';
    END IF;
    IF EXISTS (
        SELECT 1 FROM outbox_events o
         WHERE o.user_id IS NOT NULL
           AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id=o.user_id)
    ) OR EXISTS (
        SELECT 1 FROM usage_daily WHERE event_id IS NOT NULL
         GROUP BY user_id,event_id HAVING count(*) > 1
    ) OR EXISTS (
        SELECT 1 FROM chat_messages m
         WHERE m.content IS NOT NULL AND (
             m.content_ref IS NULL OR NOT EXISTS (
                 SELECT 1 FROM chat_message_contents c
                  WHERE c.user_id=m.user_id AND c.message_id=m.id AND c.content=m.content
                    AND c.retention_until >= m.created_at
             )
         )
    ) THEN
        RAISE EXCEPTION 'Legacy conversion verification failed: owner, usage, or retained chat-content relationship is inconsistent';
    END IF;
END $$;
