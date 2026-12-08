# Neon setup verification

Project: `muddy-glitter-28436720` (`fortis`), organization `org-rapid-butterfly-87713216`, branch `production`.

## Provisioning

`npm i -g neon@latest` succeeded, installing Neon CLI 9.15.0. The expired saved login was refreshed through browser OAuth and completed successfully.

The requested `neon init -y --org-id org-rapid-butterfly-87713216 --project-id muddy-glitter-28436720 --branch production --services postgres` completed. It created `neon.ts`, linked the ignored `.neon` file, installed `@neon/config` and `@neon/env`, and pulled five Neon variables into the existing ignored `.env` without exposing values in the report.

`neon deploy` reported:

```text
No changes — branch production already matches the policy.
Utilized services: Postgres
Pulled 5 Neon variables into .env
```

Before migration, a direct verified-TLS query confirmed PostgreSQL 18.7, zero public tables and no Flyway history. Migrations were first tested on a temporary copy of production, then applied through the backend to production. No schema baseline/repair or Docker-to-cloud data import was used.

## Build

`npm run build` exited 0. The command now checks shared/mobile TypeScript, cleanly compiles/packages the Java 25 backend, and exports both native JavaScript/Hermes bundles. Excerpts:

```text
[INFO] BUILD SUCCESS
Exported: dist/ios
Exported: dist/android
Fortis build passed: shared contracts, Java backend, iOS and Android bundles.
```

`npm run test:neon` passed both connection-mapping tests.

## Live database/application verification

The local backend was started against production on `127.0.0.1:8086`, using the existing developer-auth profile and with workers disabled. Application logs confirm:

```text
Successfully applied 18 migrations to schema "public", now at version v18
Started CoreApplication
```

`npm run verify:neon -- http://127.0.0.1:8086` exited 0:

```text
Health: HTTP 200 UP
Unauthenticated subscriptions: HTTP 401
Authenticated subscriptions: HTTP 200
Receipt write through backend: HTTP 201
Receipt idempotent retry: HTTP 200, same ID
Receipt read through backend: HTTP 200
Direct Neon verification: 1 stored receipt; 18 successful Flyway migrations
Synthetic receipt/workflow cleanup: verified 0 remaining receipts
Neon end-to-end verification PASSED.
```

The same flow passed on the temporary branch first. Verification creates only synthetic receipt data, revokes/removes its own temporary consent, and cleans up the corresponding receipt/workflow/outbox event. The reserved dev fixture user remains. Database URLs use verified TLS; Hikari uses the pooled host and Flyway the direct host. A scan of both mobile exports checked for the Neon URLs/password and found none. `.env` and `.neon` are ignored by Git.

## Failures encountered and resolved; limits

- The old Neon OAuth session had expired; browser sign-in refreshed it successfully.
- Initial `psql` verification needed `sslrootcert=system` to use local trusted CAs. JDBC uses the JVM trust store instead.
- The initial app launch inherited Java 21; the launcher now selects Java 25 on macOS (or accepts `FORTIS_JAVA_HOME`).
- An isolated migration attempt overlapped a clean build replacing compiled migration resources and was rolled back. It was retried after the build completed; all 18 migrations and the end-to-end checks then passed before production was migrated.

No unresolved failure remains in the requested Postgres wiring/build/API verification. This provisions Neon Postgres, not a public Java/mobile hosting deployment. Signed native binaries, real phone interaction, and external AI/mailbox/voice providers were not verified by this task. Public backend deployment must use OIDC rather than exposing developer authentication. The current branch has 18 canonical migrations; future merged migrations are applied normally by Flyway on subsequent startup.
