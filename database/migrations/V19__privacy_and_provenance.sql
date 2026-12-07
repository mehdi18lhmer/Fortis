-- Close consent, retention, traceability and tenant-deletion gaps from ARCHITECTURE.md §§6, 13, 19.

-- A connection is authorized by one explicit consent. Only Gmail discovery connections require
-- EMAIL_RECEIPT/DISCOVERY consent; other providers remain governed by their own integrations.
ALTER TABLE consents ADD CONSTRAINT consents_user_id_unique UNIQUE (user_id, id);
ALTER TABLE connections ADD COLUMN consent_id UUID;
ALTER TABLE connections
    ADD CONSTRAINT connections_consent_owner_fk
        FOREIGN KEY (user_id, consent_id) REFERENCES consents(user_id, id) ON DELETE CASCADE;
DO $$ BEGIN
    IF EXISTS (
        SELECT 1 FROM connections c
        WHERE c.provider = 'GMAIL' AND c.status = 'ACTIVE'
          AND NOT EXISTS (
              SELECT 1 FROM consents co
              WHERE co.user_id = c.user_id AND co.source_type = 'EMAIL_RECEIPT'
                AND co.purpose = 'DISCOVERY' AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL' AND co.revoked_at IS NULL
          )
    ) THEN
        RAISE EXCEPTION 'Bind every active Gmail connection to an active EMAIL_RECEIPT/DISCOVERY consent before V11';
    END IF;
END $$;
UPDATE connections c
   SET consent_id = co.id
  FROM consents co
 WHERE c.provider = 'GMAIL' AND c.status = 'ACTIVE'
   AND co.user_id = c.user_id AND co.source_type = 'EMAIL_RECEIPT'
   AND co.purpose = 'DISCOVERY' AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL' AND co.revoked_at IS NULL;

CREATE FUNCTION fortis_check_gmail_connection_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.provider = 'GMAIL' AND NEW.status = 'ACTIVE' THEN
        IF NEW.revoked_at IS NOT NULL OR (NEW.expires_at IS NOT NULL AND NEW.expires_at <= now())
           OR NEW.consent_id IS NULL OR NOT EXISTS (
            SELECT 1 FROM consents co
            WHERE co.user_id = NEW.user_id AND co.id = NEW.consent_id
              AND co.source_type = 'EMAIL_RECEIPT' AND co.purpose = 'DISCOVERY' AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL'
              AND co.revoked_at IS NULL
        ) THEN
            RAISE EXCEPTION 'An active Gmail connection requires its active discovery consent' USING ERRCODE = '23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER gmail_connection_requires_active_consent
    BEFORE INSERT OR UPDATE OF provider, status, consent_id, revoked_at ON connections
    FOR EACH ROW EXECUTE FUNCTION fortis_check_gmail_connection_consent();

ALTER TABLE email_scan_runs ADD COLUMN consent_id UUID;
ALTER TABLE email_scan_runs
    ADD CONSTRAINT scan_runs_consent_owner_fk
        FOREIGN KEY (user_id, consent_id) REFERENCES consents(user_id, id) ON DELETE CASCADE;
UPDATE email_scan_runs sr
   SET consent_id = c.consent_id
  FROM connections c
 WHERE c.user_id = sr.user_id AND c.id = sr.connection_id AND c.provider = 'GMAIL'
   AND sr.status = 'RUNNING';

CREATE FUNCTION fortis_assert_email_scan_authorized(
    p_user_id UUID, p_connection_id UUID, p_consent_id UUID
) RETURNS VOID LANGUAGE plpgsql AS $$
DECLARE provider_name TEXT;
BEGIN
    SELECT c.provider INTO provider_name
      FROM connections c
     WHERE c.user_id = p_user_id AND c.id = p_connection_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Email scan connection does not belong to user' USING ERRCODE = '23503';
    END IF;
    IF provider_name <> 'GMAIL' THEN
        RETURN;
    END IF;
    IF p_consent_id IS NULL THEN
        RAISE EXCEPTION 'Gmail scan requires explicit discovery consent' USING ERRCODE = '23514';
    END IF;

    -- Lock in a consistent order with revocation so a concurrent insert cannot pass after revoke.
    PERFORM 1 FROM consents co
     WHERE co.user_id = p_user_id AND co.id = p_consent_id
       AND co.source_type = 'EMAIL_RECEIPT' AND co.purpose = 'DISCOVERY' AND COALESCE(co.scope_json->>'provider','GMAIL')='GMAIL'
       AND co.revoked_at IS NULL
     FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Gmail scan requires active discovery consent' USING ERRCODE = '23514';
    END IF;
    PERFORM 1 FROM connections c
     WHERE c.user_id = p_user_id AND c.id = p_connection_id
       AND c.provider = 'GMAIL' AND c.status = 'ACTIVE' AND c.revoked_at IS NULL
       AND (c.expires_at IS NULL OR c.expires_at > now())
       AND c.consent_id = p_consent_id
     FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Gmail scan requires an active connection bound to that consent' USING ERRCODE = '23514';
    END IF;
END $$;

CREATE FUNCTION fortis_check_email_scan_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' OR NEW.status = 'RUNNING' THEN
        PERFORM fortis_assert_email_scan_authorized(NEW.user_id, NEW.connection_id, NEW.consent_id);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER email_scan_requires_active_consent
    BEFORE INSERT OR UPDATE OF user_id, connection_id, consent_id, status ON email_scan_runs
    FOR EACH ROW EXECUTE FUNCTION fortis_check_email_scan_consent();

CREATE FUNCTION fortis_check_email_message_scan() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE scan_consent UUID; provider_name TEXT;
BEGIN
    IF NEW.scan_run_id IS NULL THEN
        IF EXISTS (
            SELECT 1 FROM connections c WHERE c.user_id=NEW.user_id AND c.id=NEW.connection_id
              AND c.provider='GMAIL'
        ) THEN
            RAISE EXCEPTION 'Gmail message references must belong to an authorized scan' USING ERRCODE = '23514';
        END IF;
        RETURN NEW;
    END IF;
    SELECT sr.consent_id, c.provider INTO scan_consent, provider_name
      FROM email_scan_runs sr JOIN connections c ON c.user_id=sr.user_id AND c.id=sr.connection_id
     WHERE sr.user_id = NEW.user_id AND sr.connection_id = NEW.connection_id AND sr.id = NEW.scan_run_id
    ;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Email message must reference an owned scan' USING ERRCODE = '23503';
    END IF;
    IF provider_name <> 'GMAIL' THEN
        RETURN NEW;
    END IF;
    PERFORM fortis_assert_email_scan_authorized(NEW.user_id, NEW.connection_id, scan_consent);
    PERFORM 1 FROM email_scan_runs sr
     WHERE sr.user_id=NEW.user_id AND sr.connection_id=NEW.connection_id AND sr.id=NEW.scan_run_id
       AND sr.status='RUNNING'
     FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'Email message must belong to a running scan' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER email_message_requires_authorized_scan
    BEFORE INSERT OR UPDATE OF user_id, connection_id, scan_run_id ON email_message_refs
    FOR EACH ROW EXECUTE FUNCTION fortis_check_email_message_scan();

CREATE FUNCTION fortis_cancel_revoked_email_scans() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.status <> 'ACTIVE' OR NEW.revoked_at IS NOT NULL THEN
        UPDATE email_scan_runs
           SET status = 'CANCELLED', completed_at = GREATEST(started_at, now()), error_code = 'CONNECTION_REVOKED'
         WHERE connection_id = NEW.id AND status = 'RUNNING';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER connection_revocation_cancels_scans
    AFTER UPDATE OF status, revoked_at ON connections
    FOR EACH ROW EXECUTE FUNCTION fortis_cancel_revoked_email_scans();

CREATE FUNCTION fortis_revoke_email_connection_with_consent() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.revoked_at IS NULL AND NEW.revoked_at IS NOT NULL THEN
        UPDATE connections
           SET status = 'REVOKED', revoked_at = NEW.revoked_at
         WHERE user_id = NEW.user_id AND consent_id = NEW.id AND provider = 'GMAIL'
           AND status = 'ACTIVE' AND revoked_at IS NULL;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER consent_revocation_disables_gmail
    AFTER UPDATE OF revoked_at ON consents
    FOR EACH ROW EXECUTE FUNCTION fortis_revoke_email_connection_with_consent();

-- Events belonging to a user are removed when their account is erased. Existing producer payloads
-- already carry userId; public research events remain NULL and are not user-owned.
ALTER TABLE outbox_events ADD COLUMN user_id UUID;
DO $$ BEGIN
    IF EXISTS(SELECT 1 FROM outbox_events WHERE payload ? 'userId' AND payload ? 'user_id'
        AND payload->>'userId' IS DISTINCT FROM payload->>'user_id') THEN
        RAISE EXCEPTION 'V19 blocked: reconcile conflicting outbox owner aliases';
    END IF;
END $$;
UPDATE outbox_events o
   SET processed_at=COALESCE(o.processed_at,now()), error_status=COALESCE(o.error_status,'OWNER_DELETED')
 WHERE COALESCE(o.payload->>'userId',o.payload->>'user_id') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
   AND NOT EXISTS(SELECT 1 FROM users u WHERE u.id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID);
UPDATE outbox_events o
   SET user_id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID
 WHERE COALESCE(o.payload->>'userId',o.payload->>'user_id') ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
   AND EXISTS(SELECT 1 FROM users u WHERE u.id=COALESCE(o.payload->>'userId',o.payload->>'user_id')::UUID);
ALTER TABLE outbox_events
    ADD CONSTRAINT outbox_user_fk FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE;
CREATE INDEX outbox_by_user_idx ON outbox_events (user_id, created_at DESC) WHERE user_id IS NOT NULL;

-- Normalize recommendation citations so evidence and public research rows cannot silently go stale.
CREATE TABLE recommendation_sources (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    recommendation_id UUID NOT NULL,
    evidence_id UUID,
    research_finding_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT recommendation_sources_recommendation_fk
        FOREIGN KEY (user_id, recommendation_id) REFERENCES recommendations(user_id, id) ON DELETE CASCADE,
    CONSTRAINT recommendation_sources_evidence_fk
        FOREIGN KEY (user_id, evidence_id) REFERENCES evidence(user_id, id) ON DELETE CASCADE,
    CONSTRAINT recommendation_sources_research_fk
        FOREIGN KEY (research_finding_id) REFERENCES research_findings(id) ON DELETE CASCADE,
    CONSTRAINT recommendation_sources_one_source CHECK (
        (evidence_id IS NOT NULL)::INTEGER + (research_finding_id IS NOT NULL)::INTEGER = 1
    )
);
CREATE UNIQUE INDEX recommendation_sources_evidence_unique_idx
    ON recommendation_sources (user_id, recommendation_id, evidence_id) WHERE evidence_id IS NOT NULL;
CREATE UNIQUE INDEX recommendation_sources_research_unique_idx
    ON recommendation_sources (user_id, recommendation_id, research_finding_id) WHERE research_finding_id IS NOT NULL;

-- Backfill references that resolve to a known row. Unresolved legacy JSON remains visible for
-- reconciliation; new backend writes are rejected unless every evidence ID resolves.
WITH refs AS (
    SELECT r.user_id, r.id AS recommendation_id,
           CASE WHEN x.ref ~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                THEN x.ref::UUID END AS source_id
      FROM recommendations r CROSS JOIN LATERAL jsonb_array_elements_text(r.evidence_refs) x(ref)
)
INSERT INTO recommendation_sources (user_id, recommendation_id, evidence_id, research_finding_id)
SELECT refs.user_id, refs.recommendation_id,
       CASE WHEN e.id IS NOT NULL THEN refs.source_id END,
       CASE WHEN e.id IS NULL AND rf.id IS NOT NULL THEN refs.source_id END
  FROM refs
  LEFT JOIN evidence e ON e.user_id = refs.user_id AND e.id = refs.source_id
  LEFT JOIN research_findings rf ON rf.id = refs.source_id
 WHERE e.id IS NOT NULL OR rf.id IS NOT NULL
ON CONFLICT DO NOTHING;

-- The chat row holds metadata and a bounded text for now; this per-message deadline lets the
-- retention worker delete conversations predictably even if a session's deadline is absent.
ALTER TABLE chat_sessions ALTER COLUMN retention_until SET DEFAULT (now() + INTERVAL '30 days');
UPDATE chat_sessions SET retention_until = created_at + INTERVAL '30 days' WHERE retention_until IS NULL;
ALTER TABLE chat_sessions ALTER COLUMN retention_until SET NOT NULL;
ALTER TABLE evidence_texts ALTER COLUMN retention_until SET DEFAULT (now() + INTERVAL '90 days');
UPDATE evidence_texts SET retention_until = created_at + INTERVAL '90 days' WHERE retention_until IS NULL;
ALTER TABLE evidence_texts ALTER COLUMN retention_until SET NOT NULL;
ALTER TABLE chat_messages ADD CONSTRAINT chat_messages_user_id_unique UNIQUE (user_id, id);
CREATE TABLE chat_message_contents (
    user_id UUID NOT NULL,
    message_id UUID NOT NULL,
    content TEXT NOT NULL,
    retention_until TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chat_message_contents_pk PRIMARY KEY (user_id, message_id),
    CONSTRAINT chat_message_contents_owner_fk FOREIGN KEY (user_id, message_id)
        REFERENCES chat_messages(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_message_contents_length CHECK (char_length(content) <= 8000),
    CONSTRAINT chat_message_contents_retention CHECK (retention_until >= created_at)
);
INSERT INTO chat_message_contents (user_id, message_id, content, retention_until, created_at)
SELECT m.user_id, m.id, m.content,
       GREATEST(m.created_at, LEAST(COALESCE(s.retention_until, m.created_at + INTERVAL '90 days'),
                                    m.created_at + INTERVAL '90 days')),
       m.created_at
  FROM chat_messages m JOIN chat_sessions s ON s.user_id=m.user_id AND s.id=m.session_id
 WHERE m.content IS NOT NULL;
ALTER TABLE chat_messages ADD COLUMN content_ref TEXT;
UPDATE chat_messages SET content_ref = 'chat_message_contents:' || id::TEXT WHERE content IS NOT NULL;
ALTER TABLE chat_messages ADD COLUMN content_purged_at TIMESTAMPTZ;
-- Older tool-call rows can have a non-TOOL role and NULL content. Preserve those rows while
-- recording that they have no retained payload, so the new invariant is valid at migration time.
UPDATE chat_messages
   SET content_purged_at = created_at
 WHERE role <> 'TOOL' AND content_ref IS NULL;
ALTER TABLE chat_messages ADD CONSTRAINT chat_messages_content_reference_valid CHECK (
    role = 'TOOL' OR content_ref IS NOT NULL OR content_purged_at IS NOT NULL
);
-- Keep the current application's inline column during the additive storage transition.
-- Both representations receive the same deletion deadline and are purged together.
CREATE FUNCTION fortis_prepare_inline_chat_content() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.content IS NOT NULL THEN
        IF EXISTS(SELECT 1 FROM chat_sessions WHERE user_id=NEW.user_id AND id=NEW.session_id AND retention_until<NEW.created_at) THEN
            NEW.content := NULL; NEW.content_ref := NULL; NEW.content_purged_at := clock_timestamp();
        ELSE NEW.content_ref := 'chat_message_contents:' || NEW.id::TEXT;
        END IF;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER chat_inline_reference BEFORE INSERT OR UPDATE OF content ON chat_messages
    FOR EACH ROW EXECUTE FUNCTION fortis_prepare_inline_chat_content();
CREATE FUNCTION fortis_store_inline_chat_content() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.content IS NOT NULL THEN
        INSERT INTO chat_message_contents(user_id,message_id,content,retention_until,created_at)
        SELECT NEW.user_id,NEW.id,NEW.content,LEAST(s.retention_until,NEW.created_at+INTERVAL '30 days'),NEW.created_at
          FROM chat_sessions s WHERE s.user_id=NEW.user_id AND s.id=NEW.session_id
        ON CONFLICT(user_id,message_id) DO UPDATE SET content=EXCLUDED.content,
            retention_until=LEAST(chat_message_contents.retention_until,EXCLUDED.retention_until);
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER chat_inline_content AFTER INSERT OR UPDATE OF content ON chat_messages
    FOR EACH ROW EXECUTE FUNCTION fortis_store_inline_chat_content();
CREATE INDEX chat_message_contents_expiry_idx ON chat_message_contents (retention_until);
ALTER TABLE agent_runs ADD COLUMN tool_versions_json JSONB NOT NULL DEFAULT '{}'::JSONB;
ALTER TABLE agent_runs ADD CONSTRAINT agent_runs_tool_versions_object
    CHECK (jsonb_typeof(tool_versions_json) = 'object');
ALTER TABLE chat_messages ADD COLUMN tool_versions_json JSONB NOT NULL DEFAULT '{}'::JSONB;
ALTER TABLE chat_messages ADD CONSTRAINT chat_messages_tool_versions_object
    CHECK (jsonb_typeof(tool_versions_json) = 'object');
CREATE TABLE chat_message_sources (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL,
    message_id UUID NOT NULL,
    evidence_id UUID,
    research_finding_id UUID,
    assessment_id UUID,
    recommendation_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chat_sources_message_fk FOREIGN KEY (user_id, message_id)
        REFERENCES chat_messages(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_sources_evidence_fk FOREIGN KEY (user_id, evidence_id)
        REFERENCES evidence(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_sources_research_fk FOREIGN KEY (research_finding_id)
        REFERENCES research_findings(id) ON DELETE CASCADE,
    CONSTRAINT chat_sources_assessment_fk FOREIGN KEY (user_id, assessment_id)
        REFERENCES value_assessments(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_sources_recommendation_fk FOREIGN KEY (user_id, recommendation_id)
        REFERENCES recommendations(user_id, id) ON DELETE CASCADE,
    CONSTRAINT chat_sources_exactly_one_source CHECK (
        (evidence_id IS NOT NULL)::INTEGER + (research_finding_id IS NOT NULL)::INTEGER +
        (assessment_id IS NOT NULL)::INTEGER + (recommendation_id IS NOT NULL)::INTEGER = 1
    )
);
CREATE INDEX chat_sources_by_message_idx ON chat_message_sources (user_id, message_id);

CREATE FUNCTION fortis_check_chat_content_reference() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM chat_messages m WHERE m.user_id=NEW.user_id AND m.id=NEW.id)
       AND NEW.content_ref IS NOT NULL
       AND NOT EXISTS (
           SELECT 1 FROM chat_message_contents c
           WHERE c.user_id=NEW.user_id AND c.message_id=NEW.id
             AND NEW.content_ref = 'chat_message_contents:' || c.message_id::TEXT
       ) THEN
        RAISE EXCEPTION 'Chat content reference must resolve to retained message content' USING ERRCODE = '23503';
    END IF;
    RETURN NEW;
END $$;
CREATE CONSTRAINT TRIGGER chat_message_content_reference_resolves
    AFTER INSERT OR UPDATE ON chat_messages DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION fortis_check_chat_content_reference();

CREATE FUNCTION fortis_check_deleted_chat_content_reference() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM chat_messages m WHERE m.user_id=OLD.user_id AND m.id=OLD.message_id
          AND m.content_ref = 'chat_message_contents:' || OLD.message_id::TEXT
    ) THEN
        RAISE EXCEPTION 'Remove the chat content reference before deleting retained message content' USING ERRCODE = '23514';
    END IF;
    RETURN OLD;
END $$;
CREATE CONSTRAINT TRIGGER deleted_chat_content_clears_reference
    AFTER DELETE ON chat_message_contents DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION fortis_check_deleted_chat_content_reference();


