#!/usr/bin/env bash
# Uses normal libpq connection settings: PGHOST, PGPORT, PGUSER, PGDATABASE, PGPASSWORD.
# Only run against a disposable, empty database. No databases or schemas are dropped.
set -euo pipefail

database_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
psql_args=(-X -v ON_ERROR_STOP=1)

existing_relations="$(psql "${psql_args[@]}" -Atc "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'v', 'm', 'S', 'f');")"
if [[ "$existing_relations" != 0 ]]; then
    echo 'Refusing to apply the replacement baseline: public schema must be empty. Use a fresh disposable database.' >&2
    exit 1
fi

for migration in "$database_dir"/migrations/V*.sql; do
    echo "Applying ${migration##*/}"
    psql "${psql_args[@]}" -q -1 -f "$migration"
done

psql "${psql_args[@]}" -q -f "$database_dir/seeds/test_data.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/seed_rerun_test.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/constraints_test.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/traceability_test.sql"
echo 'PASS: fresh migrations, rerunnable seeds, ownership, approvals and traceability'
