# Review hardening plan

The attached review contains both valid hardening requests and already-resolved concerns. Improve the current branch without changing applied migration checksums or claiming physical-device verification.

- [x] Lift the one-app-per-subscription v1 restriction using a new forward migration; retain unique selected app identities, ownership, consent and bounded batch rules. Test two apps sharing an owned subscription.
- [x] Validate the complete analyzer response and requested service/device scope; reject incomplete, malformed or inconsistent reports as AI_BAD_RESPONSE/HTTP503. Test the private HTTP boundary and public route.
- [x] Require a valid call ID before accepting/binding voice tokens, and recheck consent after in-flight generation before returning private text. Add regressions for invalid/unbound call IDs and revocation during generation.
- [x] Prove the existing global scheduling guard with context tests; exercise V13→latest and V15→latest upgrades with legacy usage/device/consent/chat data.
- [x] Re-run backend/Python/mobile checks and update contracts/setup documentation. Record simulator/physical-device availability honestly; no native collector or usage UI is added by this review-hardening task.

Verification: Java 25 Maven verify passed 343 tests, including populated V13/V15 upgrades, scheduling, malformed HTTP reports and voice consent regressions. Python passed 914 tests; mobile passed 184 tests. Mobile TypeScript/lint and iOS/Android exports passed. No physical device audio verification was available.
