# Usage tracking implementation plan

**Goal:** Deliver backend device registration/revocation, selected Android app daily ingestion, subscription usage reads, and Fori's read-only usage tool.
**Architecture:** Extend existing devices/usage tables with hashed device credentials, explicit user-confirmed service mappings, timezone and per-day coverage. Upload requires login plus X-Fortis-Device-Token, ownership and active ANDROID_USAGE/USAGE_MONITORING consent. Python's existing Usage Analyzer computes 30 completed days of summaries, preserving unknown/zero and per-device overlap limitations. No coverage eligibility policy is approved by this change.
**Tech stack:** Spring Boot/JDBC/PostgreSQL/Flyway, FastAPI/Python, existing Groq tool loop.
**Scope:** Backend only; native Android OS permission/collection remains a separate client feature. Work in the current checkout because this slice depends on existing uncommitted voice/chat work.

- [x] Add failing endpoint/integration tests for auth, consent, registration, revocation, idempotency conflicts, owner isolation and missing-vs-zero.
- [x] Add V15 migration and usage module DTOs, repository, transactional service and controllers. Scope selected apps explicitly to owned subscriptions; atomically ingest immutable daily events; serialize revocation and ingestion.
- [x] Add typed private Python usage endpoint wrapping existing analyzer, HTTP client and subscription usage API. Test absent data, verified zero, partial days, multiple devices and revoked sources.
- [x] Connect get_usage_summary to Java/Python allowlists and shared API contracts; extend privacy export and document endpoint semantics.
- [x] Run complete backend/Python/mobile tests and typechecks; review final changes and record results.

## Decisions
- Device credential supplements the logged-in session; it cannot act as general account authentication.
- Registration is Android only and binds immutable selected-app mappings; changing selection requires registering a new device connection and revoking the old one.
- Exact retries return duplicates; changed event payloads or replacement data for an existing day return 409. Whole batches roll back on invalid rows.
- Summary window is the previous 30 completed calendar days in the user's timezone; upload dates use each device's immutable timezone. No raw activity, browser history, payment inference, or cross-device exact total is introduced.

## Verification
- Backend: 314 tests passed, including 8 usage integration tests and the Java/Python HTTP contract test.
- Python: 914 tests passed, including missing versus zero, partial zero, overlap bounds, revoked source, private authentication and timezone contract drift.
- Mobile: 182 existing tests passed; mobile lint and mobile/contracts/i18n TypeScript checks passed.
- Final review found fractional JSON coercion and mismatched timezone aliases. Both were reproduced as failing HTTP tests and fixed with a scoped strict integer deserializer and a generated pinned timezone contract.
- Live local device listing, no-source subscription summary and authenticated synthetic Python analyzer requests passed. Native Android collection remains outside this backend scope.

## Final live verification
- Device listing returns no credentials; subscription usage with no collector returns NONE_CONNECTED rather than zero.
- Authenticated private Python request using synthetic evidence reports one measured zero and one missing day distinctly.
- Broad live Fori question initially exhausted the existing tool-round limit. Added a bounded account-wide overview path to the existing tool (optional subscription_id) rather than increasing agent limits. Re-test returned HTTP 200, fallback=false, tools=[get_usage_summary]. Repository predicates retain authenticated user ownership for both single-subscription and account-wide reads.
- Multi-app sync regression confirms an absent later app/day remains missing and does not become verified zero. Final reviewer reported no blockers.
- Final full backend rerun: 314 passed; full Python rerun: 914 passed. The strengthened final multi-app assertion also passed in the 6-test Python usage API suite. Shared contracts typecheck passed after account-summary additions.

## Pre-push review follow-up
- Added an atomic user lock to voice-call admission and an eight-request concurrent regression for the hourly limit.
- Added bounded 32-day connection admission/history so replacement devices cannot overflow Python summary request limits.
- Public usage summary dependency errors return 503; Fori keeps its existing USAGE_UNAVAILABLE result.
- Mobile usage provenance labels are translated. Cancelled voice starts are isolated by a generation gate and per-attempt clients; late SDK events cannot stop a newer call.

## Final push validation
- All review findings were reproduced and resolved: concurrent voice admission, pending-call cancellation, usage-summary dependency errors, mobile usage provenance, and bounded recent device history.
- Backend verify: 317 tests passed and executable JAR built. Python: 914 tests passed. Mobile: 184 tests passed, TypeScript and lint passed. Shared contract/i18n typechecks passed.
- iOS and Android JavaScript exports were built; native microphone/audio calls still require a phone test. Web export is not configured in this repository (react-dom/react-native-web are not installed on the base branch either).
- New-content credential scan passed; root and mobile local .env files stay ignored.
