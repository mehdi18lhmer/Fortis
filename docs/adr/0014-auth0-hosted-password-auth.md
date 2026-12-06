# ADR 0014 — Auth0-hosted email/password authentication

**Status:** Accepted for implementation; production rollout requires live Auth0 configuration and validation.
**Date:** 2026-12-06

## Context

Fortis already uses Auth0 Universal Login with Authorization Code + PKCE for Google sign-in. The app's email/password form, six-digit verification screen, and account-store methods are placeholders; Fortis has no password database or email delivery service. Building those services would duplicate identity-provider responsibilities and add sensitive credential storage.

## Decision

1. Use the existing Auth0 tenant and native application for both Google and email/password authentication. Email/password uses the tenant's configured Auth0 database connection through Universal Login.
2. Keep Authorization Code + PKCE in the native app. The app may pass an email as `login_hint`, but never collects, stores, or sends a password to Fortis. Do not use the Resource Owner Password Credentials grant.
3. Start registration with Auth0's `screen_hint=signup`; Auth0 owns password policy, credential storage, password reset and verification emails. Verification uses Auth0's email link, not a Fortis-generated code.
4. Require verified email for database-connection logins with an Auth0 Post Login Action. The Action adds signed connection-strategy and email-verification claims to every supported access token; Spring Security requires these claims and rejects unverified database identities. UserInfo is optional display data, not an authorization boundary or a sign-in dependency.
5. After verification, the user returns to Fortis and signs in. Fortis opens the profile only after a usable provider access token is received. Existing issuer-and-subject identity mapping remains unchanged; Google sign-in remains available.
6. Remove the unused in-app six-digit verification route and its placeholder state/methods. The account setup progress reflects that there is no separate Fortis verification step.

## Auth0 deployment requirements

- Enable the Auth0 database connection for the native application and configure `EXPO_PUBLIC_OIDC_DATABASE_CONNECTION` to its exact name.
- Enable email verification and configure the tenant's verification email. Register `ma.fortis.app://sign-up` as an allowed application callback URL.
- Deploy a Post Login Action which blocks unverified database users and issues the signed claims required by the backend:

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

- Configure Auth0's Google social connection as before. No provider client secret belongs in the mobile app or repository.

## Consequences

- Fortis does not store passwords or verification codes and does not send authentication emails.
- Email verification is a provider-hosted link flow. If an unverified login is denied, the app explains that the user should verify the email and retry sign-in; there is no Fortis resend-code endpoint.
- Auth0 tenant configuration is required. Missing custom claims fail closed in Spring Security. Unit tests can verify request parameters, PKCE, backend claim enforcement, and session creation, but cannot prove a real tenant's callback, email delivery, or Action behavior.
- Live Auth0 verification is required before describing email/password sign-up as working in a deployed build.

## References

- [Auth0 Universal Login](https://auth0.com/docs/authenticate/login/auth0-universal-login)
- [Auth0 Authorization Code Flow with PKCE](https://auth0.com/docs/get-started/authentication-and-authorization-flow/authorization-code-flow-with-pkce)
- [Auth0 verify emails](https://auth0.com/docs/manage-users/user-accounts/verify-emails)
- [Auth0 Login Flow Actions](https://auth0.com/docs/customize/actions/flows-and-triggers/login-flow)
