# Neon Postgres setup

The project uses Neon Postgres with the existing Spring Boot JDBC/Hikari and Flyway stack. The Expo client calls the backend API; it never receives a database URL or password. Python remains a private API dependency and does not connect directly to Postgres. Auth0 remains the existing sign-in provider. No Neon Auth, Functions, storage or AI Gateway service is provisioned by this configuration.

The linked project is `muddy-glitter-28436720` in organization `org-rapid-butterfly-87713216`, branch `production`. The local link is `.neon` (ignored). `neon.ts` is the shareable service policy. Postgres is built into every project and does not need a separate `postgres: true` flag.

```sh
npm i -g neon@latest
neon init -y --org-id org-rapid-butterfly-87713216 --project-id muddy-glitter-28436720 --branch production --services postgres
neon deploy
npm run build
SERVER_PORT=8086 SERVER_ADDRESS=127.0.0.1 FORTIS_WORKERS_ENABLED=false npm run dev:neon
```

If browser login is requested, finish it in the browser. On failure, run `neon login` and retry. Deploy pulls `DATABASE_URL` and `DATABASE_URL_UNPOOLED` into the existing root `.env` (otherwise `.env.local`). These files must remain ignored. Preserve other application secrets already in that file.

The launcher derives separate JDBC connection and credential variables from the two URLs in memory. Hikari uses the pooled URL; Flyway uses the unpooled URL. TLS uses `verify-full` and the JVM trust store, rather than disabling verification or requiring a manually copied root certificate. The cloud profile keeps the pool small. Migrations are the canonical repository SQL files; never baseline or repair a foreign schema to bypass validation. Test migrations on an isolated Neon branch before changing production.

`npm run build` now checks shared/mobile TypeScript, cleanly packages Java 25 code with Maven, and exports iOS and Android JavaScript/Hermes bundles. It does not produce signed App Store binaries or deploy the Java backend to a public host. The macOS launcher selects Java 25 without changing the default system JDK; `FORTIS_JAVA_HOME` can override it. Linux/Windows must have Java 25 installed and selected.

`dev:neon` deliberately uses the existing local `dev` authentication profile plus `neon`, and requires the existing `FORTIS_DEV_PASSWORD`. Bind it to localhost. Public deployment must use the existing OIDC authentication profile and server-side Neon environment mapping instead of publishing this developer login. Background workers were disabled during verification so synthetic test receipts never call a paid model.

With the backend running locally:

```sh
npm run test:neon
npm run verify:neon -- http://127.0.0.1:8086
```

The verification checks readiness, unauthenticated rejection, authenticated reads, receipt write/read/idempotency through the backend, and direct persistence in the selected Neon branch. It removes only the synthetic receipt, workflow and consent it creates. It requires local `psql` with system CA support (`sslrootcert=system`). It does not erase an account or clear existing subscriptions. The reserved local development user remains, as in the existing dev profile.

Verification first ran on a temporary branch copied from production. Production was inspected as an empty public schema before applying the same 18 Flyway migrations. See `NEON_VERIFICATION.md` for actual command results and limitations. No existing Docker data is copied into Neon automatically.

For a local Expo client, point `EXPO_PUBLIC_API_URL` in its ignored mobile environment file at `http://localhost:8086` on the iOS simulator (Android emulator uses `http://10.0.2.2:8086`). Existing saved developer sessions can keep their old server URL; reconnect through the existing development setup screen when switching databases. Public OIDC/mobile releases require the HTTPS URL of the deployed Java backend, never a Neon database URL. The setup verification above exercises the backend/API/database path; it does not modify saved mobile sessions.
