# ADR 0006 — Gmail connection: backend-owned OAuth, encrypted token vault, scans through the receipt pipeline

**Status:** Proposed (built on 2026-12-04; awaiting the project owner's review).

**Date:** 2026-12-04

## Context

- ARCHITECTURE.md §3.1: the user explicitly connects Gmail; Spring Boot handles OAuth and keeps only a *reference* to the token, the token itself lives in secret storage. §13: OAuth state/PKCE, encrypted token storage, never a refresh token in the mobile client. §20: keep OAuth behind a feature flag until Google's review succeeds.
- No secret manager (Vault, AWS/GCP Secret Manager) is chosen yet, and the MVP runs on one PostgreSQL.
- `gmail.readonly` is a Google *restricted* scope: a public app needs Google's verification and a security assessment. Until then only the Google Cloud project's listed **test users** can connect.

## Decision

1. **Backend-owned OAuth (authorization code + PKCE S256 + single-use state).** The app calls `POST /v1/connections/email/start` (logged in, `EMAIL_RECEIPT` + `DISCOVERY` consent required) and opens the returned Google URL in the system browser. Google redirects to the backend's `GET /v1/connections/email/callback`; the backend exchanges the code with the client secret, and sends the browser back to the app with only `?gmail=connected|denied|failed`. The app never sees a token.
   - The state is stored as its SHA-256 (`oauth_states`), lives 10 minutes, and is deleted when used.
   - The return address must start with an allowlisted app prefix (`fortis.gmail.return-prefixes`; `exp://` only in dev) and carry no query/fragment: the callback is not an open redirect.
   - The only scope requested is `gmail.readonly`. If the user unticks it on Google's page, nothing is stored and the grant is revoked.
2. **TokenVault interface, V1 implementation `EncryptedTokenVault`.** Refresh tokens are encrypted with AES-256-GCM; ciphertext + nonce in `connection_secrets`, the key **outside** the database. The legacy `FORTIS_TOKEN_ENCRYPTION_KEY` configures v1; a versioned keyring (`FORTIS_TOKEN_ENCRYPTION_KEYRING`) allows decryption with retained keys and encryption with the selected active key (`FORTIS_TOKEN_ACTIVE_KEY_VERSION`). The user id and secret id are authenticated data, so a ciphertext moved to another row does not decrypt. `connections.encrypted_token_ref` holds only a versioned reference such as `vault:v1:<id>`. Access tokens are kept in memory only. Replacing the implementation with a managed secret store changes no caller.
3. **Scans reuse the receipt pipeline.** `GmailScanWorker` (outbox event `GMAIL_SCAN_REQUESTED`; one pending per connection) refreshes an access token, runs one bounded Gmail search (billing words in English/French/Arabic, last 180 days, at most 30 messages, no promotions/social), and turns each **new** message into `evidence` (`EMAIL_RECEIPT`) + `evidence_texts` + `EVIDENCE_RECEIVED`. From there it is the same Discovery Agent → "Is this right?" → user confirmation path as a pasted receipt. `email_message_refs` (unique per connection + message) guarantees each message is read once and records the outcome.
   - Only sender display name, subject, date and body text are kept (no addresses, other headers or attachments); the text follows the evidence retention (90 days).
   - Consent is checked before reading anything from Google and again before the text reaches the AI (`EMAIL_RECEIPT` + `DISCOVERY`).
4. **Disconnect and erasure.** `DELETE /v1/connections/{id}` revokes the grant at Google (best effort), deletes the secret and keeps the row as `REVOKED`. Account erasure revokes every live grant first. If Google refuses the token during a scan (the user removed Fortis in their Google account), the connection becomes `ERROR` and the app asks to reconnect.
5. **Feature flag** `fortis.gmail.enabled`: off by default, on in the dev profile. The endpoints answer 503 `gmail-unavailable` when off or when a credential / the key is missing.
6. **Operator-triggered key rotation.** Set all required old keys plus the new key in the keyring, select the new active version, then enable `FORTIS_TOKEN_ROTATION_RUN_ON_STARTUP` for exactly one backend instance. `TokenKeyRotationRunner` re-encrypts rows in bounded, independently committed batches; rerunning resumes at rows that are not on the active version. A missing key or failed authentication tag fails the run rather than skipping a secret. Keep old keys configured until the runner completes and verification shows zero rows for each old version. The flag is off by default, and no secret values are logged.

## Consequences

- Live use needs, in Google Cloud: an OAuth client of type **Web application** with the redirect URI `http://localhost:8080/v1/connections/email/callback` (dev), the Gmail API enabled, and the user's Gmail added as a **test user**. Production needs a public HTTPS redirect and Google's restricted-scope verification.
- Encryption keys are critical secrets: losing a key before all rows encrypted with it are rotated makes those tokens unreadable; leaking a key together with a database dump exposes the tokens. `key_version` already exists, so rotation needs no schema migration. Deploy the new active version to every normal backend instance first, then run one operator instance with rotation enabled. Verify that no rows use old key versions before removing old keys; retain them while any backup still contains ciphertext encrypted with those versions.
- Scans are on demand (after connecting, and "Check now"); scheduled re-scans are not built yet.
- Tested end to end against a fake Google (MockRestServiceServer) only. **Not yet verified against the real Google API.**
