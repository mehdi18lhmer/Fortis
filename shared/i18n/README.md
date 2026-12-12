# Internationalization

See [ARCHITECTURE.md §2.3](../../ARCHITECTURE.md).

## Responsibilities
- Arabic (RTL), French, English translations shared by all clients

## Mobile behavior

Choose a language from **Profile → Language**. Onboarding goes straight to account
creation and uses the saved preference or device language. Labels, dates,
amounts, inputs and navigation direction update immediately. The choice is stored
on the device and restored before the first app screen appears on the next launch.
Until a choice is saved, the app follows a supported device language, with French
as the fallback. A failed save is shown on the language screen and can be retried.

Arabic uses explicit RTL layout and text direction without restarting the app.
Email, password and numeric form inputs keep left-to-right entry. Language changes
preserve the signed-in session, current navigation and form drafts.

`mobile/src/i18n.test.ts` checks translation coverage and localized formatting;
`mobile/src/features/preferences/language.test.ts` checks persistence, racing
selections, startup fallback and storage-failure recovery.
