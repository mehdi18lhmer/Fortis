# Auth0 tenant for Fortis sign-in

Fortis signs people in with **Auth0 Universal Login** (ADR 0014): "Continue with Google" and "Continue with email"
(email/password with Auth0's email verification). Fortis never sees or stores passwords. `setup-tenant.mjs`
configures a tenant in one run, and it is safe to run again.

## 1. Create the tenant (you, about 3 minutes)

1. Sign up at [auth0.com](https://auth0.com) (the free plan is enough). Pick a region near your users (EU) and
   a tenant name, e.g. `fortis-dev`. Your domain is then `fortis-dev.eu.auth0.com`.
   Use a separate tenant (e.g. `fortis`) for production later.
2. **Applications → Applications → Create Application → Machine to Machine**, name it `fortis-setup`, and
   authorize it for the **Auth0 Management API** with these permissions:
   `read:resource_servers create:resource_servers update:resource_servers read:clients create:clients update:clients
   read:connections create:connections update:connections read:actions create:actions update:actions`
   If the script later stops with "Insufficient scope", add the scope it names and run it again.
3. Copy its **Domain**, **Client ID** and **Client Secret** into the repository's root `.env`:

```bash
AUTH0_DOMAIN=fortis-dev.eu.auth0.com
AUTH0_MANAGEMENT_CLIENT_ID=...
AUTH0_MANAGEMENT_CLIENT_SECRET=...
```

## 2. Configure it

```bash
node --env-file=.env infra/auth0/setup-tenant.mjs --dry-run   # see what it will do
node --env-file=.env infra/auth0/setup-tenant.mjs
```

It creates or updates:

| What | Value |
|---|---|
| API (token audience) | `Fortis API`, identifier `FORTIS_OIDC_AUDIENCE` (default `https://api.fortis.app`), RS256 |
| Native application | `Fortis (mobile)`: Authorization Code + PKCE, no client secret, callback `ma.fortis.app://sign-up` |
| Connections | `Username-Password-Authentication` and `google-oauth2`, enabled for the app |
| Post Login Action | `fortis-access-token-claims` ([post-login-action.js](post-login-action.js)), deployed and bound to post-login |

It prints the issuer, audience and client id. Put them in `.env` (`FORTIS_OIDC_*`) and `mobile/.env`
(`EXPO_PUBLIC_OIDC_*`). None of them is secret. You may delete the `fortis-setup` M2M app afterwards and create it
again when you need to re-run the script.

## 3. Run with real sign-in

The backend uses Auth0 tokens only with the `oidc` Spring profile. With it, the development user (HTTP Basic) is
off:

```bash
cd backend/core && ./mvnw spring-boot:run -Dspring-boot.run.profiles=dev,oidc
```

Sign-in needs a development build of the app (`npx expo run:ios`), because Auth0 returns to
`ma.fortis.app://sign-up`.

## Before launch

- **Google keys:** a new tenant's Google connection uses Auth0's *development keys*. They are for testing only:
  Auth0 shows a warning and limits them. In Google Cloud, create an OAuth client (type Web application) with the
  redirect URI `https://<your-tenant-domain>/login/callback`. Put its id and secret in Auth0 → Authentication →
  Social → google-oauth2.
- **Verification emails:** Auth0's built-in email sender is for testing. Connect your own provider under
  Branding → Email Provider.
- **Branding:** the Universal Login page can carry the Fortis logo and colours (Branding → Universal Login).
