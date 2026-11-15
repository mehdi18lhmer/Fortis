# Fortis Mobile

React Native + Expo (SDK 57) + Expo Router + TypeScript ([ARCHITECTURE.md §2.2, §4](../ARCHITECTURE.md)).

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
  features/subscriptions/    store, selectors, receipt parser, presentation, demo data
  lib/format.ts              locale-aware money and date formatting
```

## Notes

- **Data is demo data in memory** (`mockData.ts`) and resets on relaunch. The subscriptions service and API don't exist yet (§14 item 6).
- **Receipt extraction** (`receipt.ts`) is a local stand-in for the AI layer. Nothing is saved until the customer confirms.
- **Languages:** Arabic (RTL), French and English. Strings live in `shared/i18n`, and the device language picks one.
- **Motion** respects the OS "Reduce Motion" setting.

Run `npx expo install --check` after upgrading Expo to keep native versions aligned.
