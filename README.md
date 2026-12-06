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

New accounts start empty. Google and Auth0-hosted email/password sign-in require the provider setup below. Receipt forwarding remains disabled until an inbound mail provider and its signed webhook adapter are configured.

## Renewal reminders and receipt forwarding

The backend schedules renewal reminders through its transactional outbox and stores them in the user's notification inbox. Signed-in users can mark alerts read and choose a renewal lead time of 1, 3, or 7 days. The default is 7 days; existing trial reminder defaults are unchanged. Reminders are generated only for supported dates.

Push notifications are optional and require both the user's Fortis consent and the operating-system permission. The app registers an Expo push token; the backend sends a generic message that does not include receipt details. To test push on a device:

1. Configure an Expo EAS project and APNs/FCM push credentials.
2. Set `EXPO_PUBLIC_EAS_PROJECT_ID` in the mobile build environment.
3. Use an iOS/Android development or production build; push delivery is not verified by Expo Go or by this repository's automated tests.

The backend's Expo endpoint defaults to `https://exp.host/--/api/v2/push/send` and can be overridden with `FORTIS_EXPO_PUSH_ENDPOINT`.

Forwarding aliases are created only after the user grants `EMAIL_RECEIPT` / `DISCOVERY` consent. The feature is off by default. To enable it, deploy an inbound mail provider that routes the configured domain to a trusted adapter, then set `FORTIS_FORWARDING_ENABLED=true`, `FORTIS_FORWARDING_DOMAIN`, and a randomly generated `FORTIS_FORWARDING_WEBHOOK_SECRET` on the backend. The adapter must normalize each message to the canonical JSON body `{"messageId":"…","recipient":"…","text":"…"}` and sign the exact raw body with HMAC-SHA256 using the secret over `<unix-seconds>.<raw-body>`. Send that timestamp in `X-Fortis-Sent-At` and `sha256=<lowercase-hex>` in `X-Fortis-Signature`. Signatures expire after five minutes. The backend accepts plain-text receipt content only; attachment handling and an inbound provider adapter are not included, so do not enable the address until those are deployed and tested end to end.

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

### Google and email/password sign-in in Expo

Both methods use the Auth0 Native application and Fortis API with a dedicated
RS256 audience, Authorization Code and PKCE. Register
`ma.fortis.app://sign-up` as an allowed callback URL.

The Google button uses an Auth0 Google social connection. Enable it for the
Native app, configure the Google OAuth client in Auth0, and register Auth0's
callback URL with Google.

Email/password uses Auth0 Universal Login and the tenant's database connection.
Enable that connection for the Native app and enable its email-verification
flow. Register `ma.fortis.app://sign-up` as an allowed application callback
URL. Configure the tenant's verification email and deploy this Post Login
Action:

```js
exports.onExecutePostLogin = async (event, api) => {
  const strategy = event.connection.strategy;
  const emailVerified = event.user.email_verified === true;
  if (strategy === "auth0" && !emailVerified) {
    api.access.deny("EMAIL_NOT_VERIFIED", "Verify your email address before signing in.");
    return;
  }
  api.accessToken.setCustomClaim("https://fortis.app/connection_strategy", strategy);
  api.accessToken.setCustomClaim("https://fortis.app/email_verified", emailVerified);
};
```

The Action must run for both supported login connections. The backend accepts
only the `auth0` and `google-oauth2` strategies and rejects tokens without these
signed claims, so a missing Action fails closed.

Auth0 sends and verifies the email link. After verifying, the user returns to
Fortis and signs in again. Fortis does not receive or store passwords, send
verification emails, or generate verification codes. The backend requires the
signed claims above and rejects tokens missing them or identifying an
unverified database login. UserInfo is used only for optional display details;
its availability does not determine whether an otherwise valid session opens.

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
| `EXPO_PUBLIC_OIDC_DATABASE_CONNECTION` | Auth0 database connection name, defaults to `Username-Password-Authentication` |
| `EXPO_PUBLIC_EAS_PROJECT_ID` | Expo EAS project ID required for device push-token registration |

The `ma.fortis.app` scheme in `mobile/app.json` applies to both the Android
package and the iOS bundle. Rebuild the development or standalone app after
changing native linking configuration, and verify that the callback returns to
Fortis on both platforms. Live Google sign-in is native-only. The Fortis API
uses bearer headers and has no browser cookie session.

Google OAuth secrets belong in Auth0. Native Fortis stores the verified
access token in its versioned SecureStore entry. When it expires, Fortis clears
the entry and requires a new sign-in. Signing out waits for credential deletion
and shows an error if the device reports a failure. Live email/password
verification and Google sign-in must be tested against the configured Auth0
tenant before production use.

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
