# ADR 0007 — Outlook mailbox access is separate from Fortis sign-in

**Status:** Accepted for implementation; production rollout requires live Microsoft validation.
**Date:** 2026-12-06

## Context

Fortis already has a separate identity/session flow and a Gmail connector with backend-owned OAuth, provider-scoped consent, encrypted refresh-token storage, bounded scans, and a shared evidence pipeline. The product needs users to connect Outlook mailboxes without silently changing how they sign in to Fortis.

Microsoft Graph's delegated `Mail.Read` permission can read the signed-in user's mailbox. It is not a subscription-only permission. Fortis can limit its own behavior to subscription-related Inbox messages, but that does not narrow the permission granted to the Microsoft application. Work/school tenant policy may also require an administrator to approve the application.

## Decision

1. **Keep identity and mailbox access separate.** Fortis authentication remains unchanged. Microsoft authorization is only for Outlook mailbox access; its ID token is validated to identify and reconnect the mailbox, not to create or link a Fortis identity. Microsoft sign-in to Fortis and account-linking policy are out of scope.
2. **Use backend-owned Microsoft OAuth.** Spring Boot uses the Microsoft `common` authority with authorization code + PKCE, a single-use hashed state, and an OIDC nonce. The backend validates the ID-token signature, tenant issuer, audience, expiry and nonce. The mobile app opens the provider authorization URL and receives only a result deep link; no provider token reaches the app.
3. **Request delegated `Mail.Read` and explain its breadth before consent.** The scopes also include `openid`, `profile`, `email` and `offline_access` for mailbox identity and token refresh. Only request the consent after a successful Fortis sign-in. Gmail and Outlook grants are stored and checked independently.
4. **Never scan on connect or on a schedule.** After login, the app may prompt to connect if Outlook consent or a working connection is missing. Skipping is not remembered, so the prompt may recur at the next successful sign-in. Connecting only establishes the mailbox grant. A scan is queued only when the user explicitly taps **Check now**.
5. **Keep Fortis's scan narrow and bounded.** Search only the Outlook Inbox for subscription-related terms, consider the previous 180 days, and process at most 30 unique matching messages per scan. Read only the fields needed for receipt evidence (sender display name, subject, received date and body text); do not import attachments. Re-check Outlook consent before each provider request and before sending evidence to Discovery. Treat mail content as untrusted input.
6. **Use immutable message IDs and stable mailbox identity.** Send Graph's `Prefer: IdType="ImmutableId"` consistently. Hash the Microsoft subject with the application ID to form a stable internal mailbox key. When the same user reconnects that mailbox, reactivate its existing connection row and retain its message references; a rescan or another device therefore does not re-import already-seen messages.
7. **Make errors and revocation understandable.** Report tenant admin-consent requirements without bypassing them. Respect Graph `Retry-After` on throttling. Mark invalid/revoked grants as requiring reconnection. Disconnect removes Fortis's stored refresh token and stops future Fortis access; the user may also need to remove Fortis from Microsoft account or organization settings because this delegated flow does not provide Fortis a per-grant revocation endpoint.
8. **Keep the feature gated.** `FORTIS_OUTLOOK_ENABLED` is false by default. A configured application ID, secret, callback URI, encryption key, consent review and provider test are required before enabling a deployment.

## Consequences

- Gmail and Outlook can coexist without one provider's consent authorizing access to the other.
- Microsoft `Mail.Read` is broader than Fortis's Inbox-only search. The UI must continue to say so; implementation-level query limits must not be described as Microsoft-enforced scope restrictions.
- Users whose organization blocks user consent cannot connect until their administrator approves the application. Fortis does not switch accounts, elevate permission, or try a different authorization route.
- Reconnects for the same Fortis user and Microsoft mailbox retain the database connection identity and message references, preventing duplicates. A different Fortis user has a separate connection and evidence ownership.
- Outlook text enters the existing `EMAIL_RECEIPT` evidence and confirmation flow. Revoking Outlook consent prevents its evidence from reaching Discovery even if Gmail consent remains active.
- No PDF/image upload, OCR, attachment ingestion, initial scan, scheduled scan, automatic cancellation, or Microsoft-based Fortis sign-in is included.
- Integration tests use synthetic identity and Graph responses. They do not prove that a live Microsoft tenant, redirect URI, publisher verification, or tenant policy is configured correctly.

## Deployment and verification

Register a Microsoft Entra application with the backend callback URI configured for that deployment, a client secret held outside source control, and supported personal/work-school account types as intended. Configure `FORTIS_OUTLOOK_ENABLED`, `OUTLOOK_CLIENT_ID`, `OUTLOOK_CLIENT_SECRET`, and `FORTIS_OUTLOOK_REDIRECT_URI`; keep the token-encryption key in the server secret manager. Before production, verify the live redirect, consent screen, personal and work/school account behavior, tenant admin-approval response, token refresh, Graph throttling, and user-side permission removal.

## References

- [Microsoft identity platform authorization-code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow)
- [Microsoft Graph permissions reference: Mail.Read](https://learn.microsoft.com/en-us/graph/permissions-reference#mailread)
- [Microsoft Graph list messages](https://learn.microsoft.com/en-us/graph/api/user-list-messages?view=graph-rest-1.0)
- [Microsoft Graph immutable message IDs](https://learn.microsoft.com/en-us/graph/outlook-immutable-id)
- [Microsoft Graph throttling guidance](https://learn.microsoft.com/en-us/graph/throttling)
- [Microsoft Entra user-consent policies](https://learn.microsoft.com/en-us/entra/identity/enterprise-apps/configure-user-consent)
