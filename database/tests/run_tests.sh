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

# Apply in VERSION order, like Flyway: V1, V2, ..., V9, V10. A plain glob sorts alphabetically,
# which puts V10__ before V1__ ("0" sorts before "_").
while IFS= read -r name; do
    echo "Applying $name"
    psql "${psql_args[@]}" -q -1 -f "$database_dir/migrations/$name"
done < <(cd "$database_dir/migrations" && ls V*__*.sql | sort -t _ -k1.2,1n)

psql "${psql_args[@]}" -q -f "$database_dir/seeds/test_data.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/seed_rerun_test.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/constraints_test.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/traceability_test.sql"
psql "${psql_args[@]}" -q -f "$database_dir/tests/v13_regression_test.sql"
echo 'PASS: fresh migrations, rerunnable seeds, ownership, approvals, traceability and V13 regressions'
