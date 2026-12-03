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

Enable the backend `oidc` Spring profile and set `FORTIS_OIDC_ISSUER` to your
provider's HTTPS issuer URL and `FORTIS_OIDC_AUDIENCE` to a dedicated Fortis API
audience. Register the mobile client as an OIDC public client and configure
Authorization Code with PKCE. The provider must issue signed JWT access tokens
for the Fortis API audience, distinct from the mobile client's ID token audience.
Use a user grant for this API audience.

After provider sign-in, send the JWT access token in `Authorization: Bearer …`:

- `POST /v1/auth/session` opens the Fortis account and returns its profile. The
  same issuer and subject resolve to the same account across sign-ins.
- `GET /v1/me` returns the current account's profile, locale, timezone, currency,
  declared interests, context, and preference version.
- `PUT /v1/me/preferences` replaces `declaredInterests` and optional `context`.
  An empty interests array clears interests. Omitted or null context clears
  context. Optional `locale`, `timezone`, and `defaultCurrency` update account
  settings when supplied. The response is the updated profile.

The backend uses the provider's token for each request.

### Google sign-in in Expo

The Google button uses an Auth0 Google social connection with Authorization
Code and PKCE. In Auth0, create a Native application and a Fortis API with a
dedicated RS256 audience. Enable the Google connection for the Native app and
register `ma.fortis.app://sign-up` as an allowed callback URL. Configure the Google
OAuth client in Auth0 with your Google credentials and register Auth0's callback
URL with Google.

Set the backend's `FORTIS_OIDC_ISSUER` and `FORTIS_OIDC_AUDIENCE` to the Auth0
issuer and Fortis API identifier. Set the following Expo build variables in
`mobile/.env.local` for local development, or in your build environment:

| Variable | Value |
| --- | --- |
| `EXPO_PUBLIC_API_URL` | Fortis backend's HTTPS URL |
| `EXPO_PUBLIC_OIDC_ISSUER` | Same Auth0 issuer as the backend |
| `EXPO_PUBLIC_OIDC_CLIENT_ID` | Auth0 Native application's public client ID |
| `EXPO_PUBLIC_OIDC_AUDIENCE` | Same Fortis API identifier as the backend |
| `EXPO_PUBLIC_OIDC_GOOGLE_CONNECTION` | Optional connection name, defaults to `google-oauth2` |

Use a development or standalone Expo build to test the native callback scheme.
Google OAuth secrets belong in Auth0. The native app stores its access token
in SecureStore and asks the user to sign in again after it expires.
