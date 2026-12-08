# Fortis Mobile

React Native + Expo (SDK 58) + Expo Router + TypeScript ([ARCHITECTURE.md §2.2, §4](../ARCHITECTURE.md)).

Use Node 22.13+, Node 24.3+, or Node 26+. Expo SDK 58 does not support Node 23 or 25.
For physical iPhones, use the App Store Expo Go for SDK 58 and connect to the same Wi-Fi as the dev server.
An SDK 57 development build must be rebuilt before it can load this SDK 58 project.

It implements the **"Fortis App — UI UX"** design: a subscription tracker with 4 tabs (Home, Subs, Insights, Profile) and a centre **Add receipt** button.

```bash
pnpm --filter @fortis/mobile dev     # Expo dev server (press i / a for a simulator)
pnpm --filter @fortis/mobile test    # unit tests: receipt parsing + selectors
```

## Layout

```
app/                         Expo Router routes
  onboarding.tsx             3 swipeable intro pages
  connect.tsx                connect sources (also opened from Profile)
  (tabs)/                    Home · Subs · Insights · Profile + custom notched tab bar
  subscription/[id].tsx      subscription detail
  add-receipt.tsx            paste / upload / forward, then confirm & save
  alerts.tsx                 alerts + reminder timing
  choose-plan/[id].tsx       form sheet: which plan do you have?
src/
  theme.ts                   design tokens (colours, gradients, radii, shadows, fonts)
  components/                Text, Icon (design SVG paths), Tap, Motion, TabBar, ui primitives
  features/subscriptions/    on-device store, selectors, receipt parser, presentation (test fixtures in __fixtures__)
  features/account-subscriptions/  Fortis API: endpoints (api.ts), honest labels (labels.ts), review/questionnaire logic (review.ts), section + card
  api/                       client.ts (fetch + typed errors), session.tsx (SecureStore), useRemote.ts (4 screen states)
  lib/format.ts              locale-aware money and date formatting
```

## Releasing to the stores

The app is the EAS project **@fortissss/fortis** (`extra.eas.projectId` in `app.json`; push notifications use the same id). Builds run in the EAS cloud from `app.json`, so `ios/` and `android/` are generated and not kept in git.

| Profile (`eas.json`) | For | Output |
|---|---|---|
| `preview` | internal testers | iOS ad-hoc build, Android APK |
| `production` | App Store / Google Play | store builds; the build number goes up by itself (`appVersionSource: remote`) |

**A `preview` or `production` build stops on purpose** (`app.config.ts`) unless these are set on expo.dev, under fortissss/fortis → Environment variables, for that environment:

| Variable | Value |
|---|---|
| `EXPO_PUBLIC_API_URL` | the hosted backend, `https://…` (not localhost) |
| `EXPO_PUBLIC_OIDC_ISSUER` | the Auth0 tenant, e.g. `https://your-tenant.eu.auth0.com/` |
| `EXPO_PUBLIC_OIDC_CLIENT_ID` | the Auth0 native application's client id |
| `EXPO_PUBLIC_OIDC_AUDIENCE` | the Auth0 API identifier the backend checks |
| `EXPO_PUBLIC_VAPI_PUBLIC_KEY`, `EXPO_PUBLIC_VAPI_ASSISTANT_ID` | optional: voice calls with Fori |

Without them a release would fall back to `http://localhost:8080` and have no sign-in, so it could not work on a phone.

```bash
cd mobile
npx eas-cli@latest build -p ios --profile production       # first time: sign in to Apple when asked; EAS makes the certificates
npx eas-cli@latest build -p android --profile production   # first time: EAS creates and keeps the upload keystore
npx eas-cli@latest submit -p ios --profile production       # to App Store Connect (TestFlight first)
npx eas-cli@latest submit -p android --profile production   # to the Play "internal" track, as a draft
```

- **Google Play:** upload the very first `.aab` by hand in Play Console (Google requires it), then `eas submit` works. It needs a Play service-account key at `mobile/google-play-service-account.json`, which is git-ignored and never committed.
- **Push notifications:** iOS needs an APNs key and Android an FCM v1 key. Add both with `npx eas-cli@latest credentials`.
- **Encryption:** `ios.config.usesNonExemptEncryption: false`, because Fortis only uses standard HTTPS. App Store Connect therefore does not ask the export question for each build.

## Notes

- **No demo data.** The app starts empty. Guest receipt entries stay in a separate in-memory guest profile. After SecureStore successfully clears a signed-in session, the account-scoped in-memory view is evicted; Fortis account records remain in PostgreSQL and are reloaded from the backend on sign-in. On-device guest entries reset when the app is relaunched.
- **Fortis backend (first slice, ARCHITECTURE.md §18 step 10).** The Subscriptions tab has a **"From your Fortis account"** section that reads `GET /v1/subscriptions` from `backend/core`, and each card opens a detail screen (`app/account-subscription/[id].tsx`) with the evidence quotes and value check. Cards say unknown as unknown, show where a renewal date came from, and never show a value label the team has not approved.
- **Receipt → review → confirm (connected to the backend).** "Add receipt" sends the pasted text to Fortis (`POST /v1/evidence/receipts`, with an idempotency key so a retry is never a second receipt). `receipt-status/[id]` waits while the Discovery Agent reads it, then `review-discovery/[id]` shows each proposed field with the receipt words that support it. The user fixes anything wrong and confirms, or says it is not a subscription. Pending proposals are listed in `discoveries` ("To review" on the Subscriptions tab). `questionnaire/[id]` collects the 4 answers the value check needs (from the subscription detail). The first time, the backend answers 403 "consent required": the app shows what Fortis will do with the receipt and grants exactly that consent (`features/account-subscriptions/consent.ts`; never a consent or text version it did not show), then sends the receipt again. Without a backend connection, "Add receipt" keeps the on-device flow.
- **Chat with Fori** (`app/chat.tsx`) opens from the centre button of the tab bar. It sends the question to `POST /v1/chat/messages`; the backend's Chatbot Agent answers only from the signed-in user's own Fortis facts and the app shows which facts it used. ADR 0009: the latest conversation loads again when the chat opens (kept 30 days; **New chat** deletes it); buttons under an answer (check official prices, review what Fortis found, add a receipt) start another agent only when tapped; ADR 0010: the **call** button starts a Vapi voice call with Fori. Vapi hears and speaks; the answers come from the same chat and appear in it when the call ends. The first call asks for the voice consent (Profile › Privacy turns it off). Vapi needs native WebRTC, so it needs a development build (`npx expo run:ios`) and `EXPO_PUBLIC_VAPI_PUBLIC_KEY` + `EXPO_PUBLIC_VAPI_ASSISTANT_ID` in `mobile/.env`; in Expo Go the call button is hidden. Setup: `infra/vapi/README.md`.
- **Authentication** uses the configured `*.auth0.com` tenant in a native Android or iOS build. Google uses an Auth0 social connection; email/password uses Auth0 Universal Login and a database connection with provider-managed email verification links. Fortis does not handle passwords or verification codes. Custom domains are unsupported. See the [production configuration](../README.md#production-identity-and-profile-api).
- **Development sign-in** (`app/dev/backend.tsx`) uses HTTP Basic with the dev fixture user. Open it from the Subscriptions tab ("Developer: connect to the Fortis backend") or with `exp://<host>/--/dev/backend`. Use `http://localhost:8080` on the iOS simulator, `http://10.0.2.2:8080` on the Android emulator, or your computer's network address on a phone. `EXPO_PUBLIC_API_URL` sets the default.
- **Receipt extraction** (`receipt.ts`) is a local stand-in for the AI layer. Nothing is saved until the customer confirms.
- **Languages:** Arabic (RTL), French and English. Strings live in `shared/i18n`, and the device language picks one.
- **Motion** respects the OS "Reduce Motion" setting.

Run `npx expo install --check` after upgrading Expo to keep native versions aligned.

The pnpm package extension in the root `package.json` supplies Daily's undeclared `@expo/plist` dependency
so its config plugin can load during Expo startup. The Daily plugin still declares Expo support below SDK 58;
native Vapi builds need separate compatibility validation. Expo Go does not load Vapi's native modules.
