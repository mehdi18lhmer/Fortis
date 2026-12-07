# Fortis architecture review

Team discussion brief for [PR #420](https://github.com/mehdi18lhmer/Fortis/pull/420), reviewed at commit `5df9f0d`. The existing Expo → Spring Boot → PostgreSQL setup and private Python AI service can support the proposed fixes. This brief proposes changes for discussion.

GitHub's `check` and `secrets` jobs passed. Both Python jobs failed. Earlier local runs passed 104 mobile tests and 25 targeted backend tests. Live native sign-in and the multi-worker receipt scenario remain unverified. [GitHub CI run](https://github.com/mehdi18lhmer/Fortis/actions/runs/47410845730)

**Branch update at `b71f5ad`.** The findings below describe the original review snapshot. Later commits excluded the incompatible OpenTelemetry release, added server-side privacy export and deletion requests, enforced consent at receipt intake, and added Gmail integration code. Recheck those flows and their CI results against the updated branch before treating the original findings as open.

## 1. Python CI and dependency compatibility

**Use case and failure.** CI installs the AI service from scratch. The failing job resolved FastAPI `0.165.1` and OpenTelemetry API `1.46.0`. FastAPI passed positional arguments to `get_logger` that OpenTelemetry made keyword-only. Several API tests failed before reaching Fortis application logic. A fresh deployment resolving the same pair can hit the same error. GitHub CI also has no Java job to catch regressions in OIDC or Flyway migrations. [AI dependencies](../ai/service/pyproject.toml) · [CI workflow](../.github/workflows/ci.yml)

**Proposed solution.** Test FastAPI `0.165.2` or OpenTelemetry API `1.46.1`, which address the compatibility issue. Record the verified dependency set in a lockfile or constraints file shared by CI and deployment. Add a Java 25 CI job for backend tests with PostgreSQL. [FastAPI releases](https://fastapi.tiangolo.com/release-notes/) · [OpenTelemetry releases](https://github.com/open-telemetry/opentelemetry-python/releases) · [pip guidance on repeatable installs](https://pip.pypa.io/en/stable/topics/repeatable-installs/)

**Acceptance criteria.** Fresh installs pass pytest on Python 3.11 and 3.14. GitHub CI runs the Java tests, including the OIDC profile integration test against PostgreSQL with Flyway migrations.

## 2. Account deletion and receipt retention

**Use case and failure.** A signed-in customer chooses “Delete all your data.” The confirmation promises removal of subscriptions, receipts, and alerts. The handler signs out and clears local state without requesting deletion from the server. Raw receipt text also receives a retention deadline, but the review found no backend job that purges expired receipt text. [Profile action](../mobile/app/(tabs)/profile.tsx) · [Receipt storage](../backend/core/src/main/java/com/fortis/ingestion/JdbcReceiptRepository.java)

**Proposed solution.** Label the existing action “Clear data on this device” while it remains local. Before public release, provide an authenticated, retry-safe account deletion flow. Disable access when deletion is accepted, report progress accurately, and define how subscriptions, receipts, derived data, and documented retention exceptions are handled. Add a scheduled job to purge expired raw receipt text. Prevent queued work from recreating data for a deleted account. [Apple guidance on account deletion](https://developer.apple.com/go/?id=ar-ad-support)

**Acceptance criteria.** Clearing device data leaves the account available on another device. A completed server deletion blocks future sign-in to that account and removes the records covered by the policy. Repeating a deletion request gives a consistent result. Expired raw text is purged while unexpired records remain available.

## 3. Mobile session expiry and recovery

**Use case and failure.** A token expires while a customer is on a tab or while the app is in the background. If SecureStore deletion fails, the provider reports `storageError`. Only the index route offers a retry, so the active screen can remain visible without a clear way to recover. [Session provider](../mobile/src/api/session.tsx) · [Index route](../mobile/app/index.tsx)

**Proposed solution.** Handle expiry and storage errors at the root navigation level. Check expiry when the app returns to the foreground. Give users a retry when credential deletion fails and a sign-in action after expiry cleanup succeeds. Preserve guest access and the current explicit re-login policy. [Expo protected routes](https://docs.expo.dev/router/advanced/protected/) · [React Native AppState](https://reactnative.dev/docs/appstate)

**Acceptance criteria.** Cover expiry on an active tab, expiry during backgrounding, failed cleanup followed by retry, and explicit sign-out failure. Guest receipts remain available to the guest profile. A real Google login returns to Fortis in both signed Android and iOS builds.

## 4. Receipt worker leases and terminal failures

**Use case and failure.** Several receipt extractions run slowly. Discovery claims up to ten jobs under a two-minute lease and processes them sequentially. With a 30-second AI timeout, later jobs can become eligible for another worker before the first worker reaches them. Completion updates use the event ID alone, so a stale worker can still update the event. After retry exhaustion, the outbox can stop retrying while the receipt still shows `RECEIVED`. [Discovery worker](../backend/core/src/main/java/com/fortis/discovery/DiscoveryWorker.java) · [Outbox implementation](../backend/core/src/main/java/com/fortis/common/outbox/JdbcOutbox.java)

**Proposed solution.** Claim jobs when capacity is available. Give each claim an ownership token and require that token for completion, retry, and terminal failure updates. Keep receipt result writes idempotent. Publish a terminal processing failure to mobile so the customer can understand what happened and retry when appropriate. [AWS transactional outbox guidance](https://docs.aws.amazon.com/prescriptive-guidance/latest/cloud-design-patterns/transactional-outbox.html)

**Acceptance criteria.** In a two-worker PostgreSQL test, delay processing beyond a lease and verify that a stale worker cannot overwrite a newer outcome. Retries produce one canonical result. Exhausted retries appear as a terminal failure in the app.

## 5. Receipt retry after an app restart

**Use case and failure.** PostgreSQL commits a receipt, but the phone loses the response. The user closes the app and tries again. The idempotency key lived in screen state, so a new submission can use a different key and create duplicate evidence. [Mobile receipt submission](../mobile/app/add-receipt.tsx) · [Backend receipt deduplication](../backend/core/src/main/java/com/fortis/ingestion/JdbcReceiptRepository.java)

**Proposed solution.** Persist a short-lived pending submission record scoped to the account. Reuse its key when retrying the same submission, including after restart. Store only the data needed for recovery, clear the record after confirmation, and keep new submissions distinct from retries.

**Acceptance criteria.** Simulate a committed request with a dropped response, restart the app, and retry. The backend returns the original receipt ID and keeps one evidence record. Switching accounts never exposes or retries another account's pending submission.

## Decisions for the team

1. **PR #420:** Agree on the session recovery behavior and who will verify real Google sign-in on Android and iOS. Restore green CI before merge.
2. **Public release:** Agree on the deletion promise, what server data must be removed, and who owns receipt retention.
3. **Receipt processing:** Agree on the lease and retry behavior before running multiple worker replicas. Decide how long mobile should keep a pending receipt submission.
