-- Consent rules for POST/DELETE /v1/consents (ARCHITECTURE.md §6.1, §13, §19.1).
--
-- 1. At most ONE active consent per (user, source, purpose). The backend serializes consent
--    changes per user, and this unique index is the last line of defence: two requests at the
--    same moment can never leave two active consents for the same source and purpose.
--    Revoked rows are kept (they are the record of what the user agreed to, and when), so the
--    index only covers rows with revoked_at IS NULL.
--    Fails if a database already holds duplicate active consents: reconcile those first.
DROP INDEX IF EXISTS consents_active_by_user_idx;
CREATE UNIQUE INDEX consents_one_active_idx
    ON consents (user_id, source_type, purpose)
    WHERE revoked_at IS NULL;

-- 2. The user's consent history, newest first (GET /v1/consents), without a full table scan.
CREATE INDEX consents_by_user_idx ON consents (user_id, granted_at DESC);

-- 3. scope_json is always a JSON object (e.g. {"labels": ["receipts"]}), never a list or a string.
ALTER TABLE consents
    ADD CONSTRAINT consents_scope_object CHECK (jsonb_typeof(scope_json) = 'object');
