# Fortis

**Subscription intelligence — not a bank.** Fortis finds your subscriptions from the receipts and sources you choose, tracks renewals and costs, and explains what to keep, review, or replace.

👉 Read **[ARCHITECTURE.md](ARCHITECTURE.md)** first. It is the source of truth.

## Repository layout

```
mobile/                Expo (React Native) app — the product
backend/core/          Spring Boot modular monolith — the only system of record (§5)
ai/service/            Python analyzers: financial, usage, monitoring, coordinator (ADR 0003)
database/              PostgreSQL migrations (§6)
shared/
  contracts/           Shared TypeScript types
  i18n/                Arabic (RTL), French, English
infra/                 Local PostgreSQL + SearXNG web search (Docker)
docs/                  ADRs + archived neobank architecture (history only)
```

## Getting started

```bash
pnpm install
pnpm --filter @fortis/mobile dev   # Expo app
pnpm test                          # TypeScript tests
pnpm infra:up                      # local PostgreSQL + SearXNG (needs Docker and .env)

cd ai/service && python3 -m venv .venv && source .venv/bin/activate
pip install -e ".[test]" && python -m pytest   # Python analyzer tests
```

New accounts start empty. Google sign-in requires the provider setup below. Password sign-in, Gmail mailbox access, and receipt forwarding are still pending.

## Production identity and profile API

Enable the backend `oidc` Spring profile. Configure `FORTIS_OIDC_ISSUER` as the
HTTPS root of your `*.auth0.com` tenant (for example `https://your-tenant.eu.auth0.com/`),
`FORTIS_OIDC_AUDIENCE` as a dedicated Fortis API audience, and
`FORTIS_OIDC_CLIENT_ID` as the native app's public client ID. Use Auth0's default
JWT access-token profile with RS256, a user grant, and Authorization Code with
PKCE. Spring Boot canonicalizes the tenant root and checks discovery once at
startup. It requires the exact issuer and same-tenant JWKS URL, forbids redirects,
and uses Nimbus's in-memory key cache for signing-key rotation.
Custom domains are unsupported. The backend rejects them at startup before
making a discovery request, and the mobile app requires the same tenant domain.
Tokens must include `iat` and `exp` and carry an `azp` matching the native client ID.

After provider sign-in, send the JWT access token in `Authorization: Bearer …`:

- `POST /v1/auth/session` initializes and returns the Fortis profile along with
  the verified token issuer, audience, and expiry. The same issuer and subject
  resolve to the same account across sign-ins.
- `GET /v1/me` returns the current account's profile, locale, timezone, currency,
  declared interests, context, and preference version.
- `PUT /v1/me/preferences` replaces `declaredInterests` and optional `context`.
  An empty interests array clears interests. Omitted or null context clears
  context. Optional `locale`, `timezone`, and `defaultCurrency` update account
  settings in the same transaction. Each write must include the
  `preferenceVersion` from the last profile read. If another write has changed
  it, the API responds with `409 Conflict` and the client must reload the profile.

The backend uses the provider's token for each request.

### Google sign-in in Expo

The Google button uses an Auth0 Google social connection with Authorization
Code and PKCE. In Auth0, create a Native application and a Fortis API with a
dedicated RS256 audience. Enable the Google connection for the Native app and
register `ma.fortis.app://sign-up` as an allowed callback URL. Configure the Google
OAuth client in Auth0 with your Google credentials and register Auth0's callback
URL with Google.

Use the same issuer, API identifier, and native client ID on both sides.
Set the following Expo build variables in
`mobile/.env.local` for local development, or in your build environment:

| Variable | Value |
| --- | --- |
| `EXPO_PUBLIC_API_URL` | Fortis backend's HTTPS URL |
| `EXPO_PUBLIC_OIDC_ISSUER` | Same Auth0 issuer as the backend |
| `EXPO_PUBLIC_OIDC_CLIENT_ID` | Auth0 Native application's public client ID |
| `EXPO_PUBLIC_OIDC_AUDIENCE` | Same Fortis API identifier as the backend |
| `EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION` | Optional connection name, defaults to `google-oauth2` |

The `ma.fortis.app` scheme in `mobile/app.json` applies to both the Android
package and the iOS bundle. Rebuild the development or standalone app after
changing native linking configuration, and verify that the callback returns to
Fortis on both platforms. Live Google sign-in is native-only. The Fortis API
uses bearer headers and has no browser cookie session.

Google OAuth secrets belong in Auth0. Native Fortis stores the verified
access token in its versioned SecureStore entry. When it expires, Fortis clears
the entry and requires a new sign-in. Signing out waits for credential deletion
and shows an error if the device reports a failure.

### OAuth token encryption key rotation

The backend keeps old and active AES-256-GCM keys outside PostgreSQL. Existing
deployments using `FORTIS_TOKEN_ENCRYPTION_KEY` continue to use key version
`v1`. For a rotation, configure `FORTIS_TOKEN_ENCRYPTION_KEYRING` with all
required versions, for example `v1=<old-base64>;v2=<new-base64>`, and set
`FORTIS_TOKEN_ACTIVE_KEY_VERSION=v2` on every backend instance. Keep the old
key available until all corresponding rows have been rotated.

After all normal instances are using the new active version, run exactly one
backend instance with `FORTIS_TOKEN_ROTATION_RUN_ON_STARTUP=true`. It processes
secrets in batches of 100; completed batches remain committed if the process is
interrupted, and a later run resumes from the remaining old-version rows. The
run fails on a missing key or invalid ciphertext instead of skipping that
secret. Verify progress with
`SELECT key_version, count(*) FROM connection_secrets GROUP BY key_version;`.
After the runner completes, verify zero old-version rows with
`SELECT count(*) FROM connection_secrets WHERE key_version <> 'v2';` (replace
`v2` with the active version). Keep old keys configured until that query returns
zero, and retain them until no retained database backups contain ciphertext
encrypted with those versions. Never enable the run flag on every replica.
