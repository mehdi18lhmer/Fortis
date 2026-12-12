-- Do not silently choose which duplicate account survives. Operators must resolve any reported
-- duplicate identities explicitly, then re-run the migration on a clean Flyway attempt.
DO $$ BEGIN
    IF EXISTS (
        SELECT lower(btrim(email)) FROM users WHERE email IS NOT NULL
         GROUP BY lower(btrim(email)) HAVING count(*) > 1
    ) THEN
        RAISE EXCEPTION 'V12 blocked: duplicate emails ignoring case/whitespace; reconcile accounts explicitly before retrying';
    END IF;
END $$;
UPDATE users SET email = lower(btrim(email)) WHERE email IS NOT NULL AND email <> lower(btrim(email));
ALTER TABLE users DROP CONSTRAINT users_email_unique;
CREATE UNIQUE INDEX users_email_ci_unique_idx ON users (lower(email)) WHERE email IS NOT NULL;
CREATE FUNCTION fortis_normalize_user_email() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.email IS NOT NULL THEN NEW.email := lower(btrim(NEW.email)); END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER users_normalize_email BEFORE INSERT OR UPDATE OF email ON users
    FOR EACH ROW EXECUTE FUNCTION fortis_normalize_user_email();

-- Durable delivery attempts live on the notification record; outbox retry metadata remains the
-- source for work scheduling and terminal/permanent failure.
ALTER TABLE notifications ADD COLUMN attempt_count INTEGER NOT NULL DEFAULT 0;
ALTER TABLE notifications ADD COLUMN last_attempt_at TIMESTAMPTZ;
ALTER TABLE notifications ADD COLUMN error_code TEXT;
ALTER TABLE notifications ADD CONSTRAINT notifications_attempt_count_nonnegative CHECK (attempt_count >= 0);
CREATE INDEX outbox_terminal_retention_idx ON outbox_events (processed_at, id) WHERE processed_at IS NOT NULL;
CREATE INDEX outbox_unprocessed_claim_idx ON outbox_events (event_type, available_at, created_at)
    WHERE processed_at IS NULL;

-- Make source writes retry-safe: one copy of each citation per message, in every supported source kind.
CREATE UNIQUE INDEX chat_sources_evidence_once_idx ON chat_message_sources (user_id, message_id, evidence_id)
    WHERE evidence_id IS NOT NULL;
CREATE UNIQUE INDEX chat_sources_research_once_idx ON chat_message_sources (user_id, message_id, research_finding_id)
    WHERE research_finding_id IS NOT NULL;
CREATE UNIQUE INDEX chat_sources_assessment_once_idx ON chat_message_sources (user_id, message_id, assessment_id)
    WHERE assessment_id IS NOT NULL;
CREATE UNIQUE INDEX chat_sources_recommendation_once_idx ON chat_message_sources (user_id, message_id, recommendation_id)
    WHERE recommendation_id IS NOT NULL;

-- Use one database-owned updated_at policy for every table that exposes that column.
CREATE FUNCTION fortis_touch_updated_at() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (to_jsonb(NEW) - 'updated_at') IS DISTINCT FROM (to_jsonb(OLD) - 'updated_at') THEN
        NEW.updated_at := clock_timestamp();
    ELSE
        NEW.updated_at := OLD.updated_at;
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER subscriptions_touch_updated_at BEFORE UPDATE ON subscriptions
    FOR EACH ROW EXECUTE FUNCTION fortis_touch_updated_at();
CREATE TRIGGER user_preferences_touch_updated_at BEFORE UPDATE ON user_preferences
    FOR EACH ROW EXECUTE FUNCTION fortis_touch_updated_at();
CREATE TRIGGER recommendations_touch_updated_at BEFORE UPDATE ON recommendations
    FOR EACH ROW EXECUTE FUNCTION fortis_touch_updated_at();
CREATE TRIGGER service_identity_map_touch_updated_at BEFORE UPDATE ON service_identity_map
    FOR EACH ROW EXECUTE FUNCTION fortis_touch_updated_at();
CREATE TRIGGER reminders_touch_updated_at BEFORE UPDATE ON reminders
    FOR EACH ROW EXECUTE FUNCTION fortis_touch_updated_at();
