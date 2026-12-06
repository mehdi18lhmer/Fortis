# Fori experience refresh

User-approved references: white/blue Fori chat; one-time first-chat welcome inspired by the third image; full-screen Vapi call stage; hero authentication entry plus clean form; separate privacy and chat-rating screens; Fori waiting states. The user confirmed the rating screen is separate from privacy.

Use the existing Fori mascot, real chat/Google-auth/Vapi integrations, safe-area layouts, and shared English/French/Arabic copy. Do not add unsupported Apple/phone login buttons. Privacy content explains actual Fortis behavior without granting consent. Chat ratings are optional and saved locally until a backend feedback endpoint exists. Keep pending backend review-hardening work intact.

Implement shared welcome/waiting/call components, refreshed authentication entry, persisted first-chat introduction, privacy and rating routes, then verify TypeScript/lint/tests and simulator screenshots. Native phone audio remains a separate hardware verification.

Implemented and checked: mobile TypeScript/lint, 184 tests, iOS and Android production JavaScript/Hermes exports. Inspected authentication, welcome, privacy, rating, waiting and call-stage screens on the iPhone simulator. Call preview is development-only and does not establish a real audio connection. Captions scroll within a bounded region; mute uses the actual SDK. Ratings remain local; production email/password handlers retain their existing availability limits. Google remains the supported provider.
