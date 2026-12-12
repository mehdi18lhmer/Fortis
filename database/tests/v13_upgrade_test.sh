#!/usr/bin/env bash
# V13 upgrade regression with legacy chat rows present before V11/V13.
# Run only against a fresh, disposable PostgreSQL database. Never creates or drops a database.
set -euo pipefail

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
psql_args=(-X -v ON_ERROR_STOP=1)
relations="$(psql "${psql_args[@]}" -Atc "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public' AND c.relkind IN ('r','p','v','m','S','f');")"
if [[ "$relations" != 0 ]]; then
    echo 'Refusing V13 upgrade regression: public schema must be empty; use a fresh disposable database.' >&2
    exit 1
fi

while IFS= read -r migration; do
    version="${migration#V}"
    version="${version%%_*}"
    if (( version <= 18 )); then
        echo "Applying $migration"
        psql "${psql_args[@]}" -q -1 -f "$root/database/migrations/$migration"
    fi
done < <(cd "$root/database/migrations" && ls V*__*.sql | sort -V)

psql "${psql_args[@]}" -q -1 <<'SQL'
INSERT INTO users (id, identity_ref) VALUES
 ('00000000-0000-4000-8000-000000000091','v13-chat-expired'),
 ('00000000-0000-4000-8000-000000000092','v13-chat-short-retention');
INSERT INTO chat_sessions (id,user_id,created_at,retention_until) VALUES
 ('f0000000-0000-4000-8000-000000000091','00000000-0000-4000-8000-000000000091','2020-01-01T00:00:00Z','2020-01-02T00:00:00Z'),
 ('f0000000-0000-4000-8000-000000000092','00000000-0000-4000-8000-000000000092','2020-01-01T00:00:00Z','2020-01-13T00:00:00Z');
INSERT INTO chat_messages (id,user_id,session_id,role,content,created_at) VALUES
 ('f1000000-0000-4000-8000-000000000091','00000000-0000-4000-8000-000000000091','f0000000-0000-4000-8000-000000000091','USER','legacy content past session deadline','2020-01-03T00:00:00Z'),
 ('f1000000-0000-4000-8000-000000000092','00000000-0000-4000-8000-000000000092','f0000000-0000-4000-8000-000000000092','USER','legacy content inside session deadline','2020-01-03T00:00:00Z');
INSERT INTO outbox_events(idempotency_key,event_type,aggregate_id,payload)
VALUES ('legacy-snake-owner','ANALYSIS_REQUESTED','00000000-0000-4000-8000-000000000091',
        '{"user_id":"00000000-0000-4000-8000-000000000091"}');
SQL

for migration in V19__privacy_and_provenance.sql V20__delivery_charges_identity_and_retention.sql V21__preserve_chat_retention_deadlines.sql V22__provider_news.sql; do
    echo "Applying $migration"
    psql "${psql_args[@]}" -q -1 -f "$root/database/migrations/$migration"
done

psql "${psql_args[@]}" -v ON_ERROR_STOP=1 <<'SQL'
DO $$ BEGIN
    IF NOT EXISTS(SELECT 1 FROM outbox_events WHERE idempotency_key='legacy-snake-owner'
        AND user_id='00000000-0000-4000-8000-000000000091') THEN
        RAISE EXCEPTION 'FAIL: legacy snake-case outbox ownership was not backfilled';
    END IF;
    IF EXISTS (SELECT 1 FROM chat_message_contents WHERE message_id='f1000000-0000-4000-8000-000000000091')
       OR NOT EXISTS (SELECT 1 FROM chat_messages WHERE id='f1000000-0000-4000-8000-000000000091'
                      AND content_ref IS NULL AND content_purged_at IS NOT NULL) THEN
        RAISE EXCEPTION 'FAIL: V13 did not purge legacy content whose session deadline predates message creation';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM chat_message_contents c JOIN chat_sessions s USING (user_id)
                    WHERE c.message_id='f1000000-0000-4000-8000-000000000092'
                      AND c.retention_until=s.retention_until AND c.retention_until='2020-01-13T00:00:00Z') THEN
        RAISE EXCEPTION 'FAIL: V13 changed a valid earlier session deadline';
    END IF;
    IF to_regclass('public.news_checks') IS NULL OR to_regclass('public.news_items') IS NULL
       OR NOT EXISTS (
           SELECT 1 FROM pg_constraint
            WHERE conrelid='public.workflow_runs'::regclass
              AND conname='workflow_runs_workflow_valid'
              AND pg_get_constraintdef(oid) LIKE '%NEWS_CHECK%'
       ) THEN
        RAISE EXCEPTION 'FAIL: V22 provider news schema or workflow type is missing after the V18 upgrade';
    END IF;
    RAISE NOTICE 'PASS: V13 retention repair and V22 schema apply after the V18 history';
END $$;
SQL
