-- Seeds own their transaction. Temporary snapshots survive that commit in this session.
CREATE TEMP TABLE fixture_snapshot (table_name TEXT PRIMARY KEY, row_digest TEXT);
CREATE TEMP TABLE fixture_locale AS
SELECT id, locale FROM users WHERE id = '00000000-0000-4000-8000-000000000001';
UPDATE users SET locale = 'ar' WHERE id = '00000000-0000-4000-8000-000000000001';

DO $$
DECLARE fixture_table RECORD;
BEGIN
    FOR fixture_table IN
        SELECT tablename FROM pg_tables WHERE schemaname = 'public'
    LOOP
        EXECUTE format(
            'INSERT INTO fixture_snapshot SELECT %L, md5(COALESCE(string_agg(to_jsonb(t)::text, '''' ORDER BY to_jsonb(t)::text), '''')) FROM %I t',
            fixture_table.tablename, fixture_table.tablename);
    END LOOP;
END $$;

\ir ../seeds/test_data.sql

DO $$
DECLARE fixture_table RECORD; current_digest TEXT;
BEGIN
    IF (SELECT count(*) FROM fixture_snapshot) <> (SELECT count(*) FROM pg_tables WHERE schemaname='public') THEN
        RAISE EXCEPTION 'FAIL: expected a snapshot of every Fortis table';
    END IF;
    FOR fixture_table IN SELECT * FROM fixture_snapshot LOOP
        EXECUTE format('SELECT md5(COALESCE(string_agg(to_jsonb(t)::text, '''' ORDER BY to_jsonb(t)::text), '''')) FROM %I t', fixture_table.table_name)
            INTO current_digest;
        IF current_digest IS DISTINCT FROM fixture_table.row_digest THEN
            RAISE EXCEPTION 'FAIL: seed rerun changed fixture rows in %', fixture_table.table_name;
        END IF;
    END LOOP;
    RAISE NOTICE 'PASS: seed rerun leaves every table and existing fixture values unchanged';
END $$;

UPDATE users u SET locale = f.locale FROM fixture_locale f WHERE u.id = f.id;
