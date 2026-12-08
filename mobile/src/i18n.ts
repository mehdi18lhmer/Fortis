// Mobile i18n — Arabic (RTL), French, English (ARCHITECTURE.md §15 rule 12).
//
// The language starts from the device and can be changed at runtime in Profile settings. Screens that
// can be on screen during a change call useLanguage() so they re-render; the root layout applies the
// writing direction (`direction: rtl`) so Arabic flips the layout immediately, without a restart.
import AsyncStorage from "@react-native-async-storage/async-storage";
import { isRtl, resources, type Language } from "@fortis/i18n";
import { getLocales } from "expo-localization";
import { useSyncExternalStore } from "react";
import { I18nManager, type TextStyle } from "react-native";
import { createLanguageStore } from "./features/preferences/language";

export type { Language } from "@fortis/i18n";

const store = createLanguageStore(AsyncStorage, getLocales()[0]?.languageCode);

// Direction is explicit on the app/navigation roots, so Arabic works immediately. Native auto-swapping
// would also mirror physical offsets and require a restart; don't mix it with our runtime direction.
I18nManager.allowRTL(false);
I18nManager.forceRTL(false);

export function getLanguage(): Language {
  return store.getLanguage();
}

export function isRtlLanguage(language: Language = getLanguage()): boolean {
  return isRtl(language);
}

/** BCP-47 tag for Intl formatting. Moroccan locales keep Latin digits. */
export function getLocale(language: Language = getLanguage()): string {
  return ({ ar: "ar-MA", fr: "fr-MA", en: "en-US" } as const)[language];
}

export const setLanguage = store.setLanguage;
export const initializeLanguage = store.initialize;

/** Used by the splash screen so the first visible screen uses the saved language. */
export function useLanguageReady(): boolean {
  return useSyncExternalStore(store.subscribe, store.isReady, store.isReady);
}

/** The current language; re-renders the caller when it changes. */
export function useLanguage(): Language {
  return useSyncExternalStore(store.subscribe, getLanguage, getLanguage);
}

/** Text inputs need an explicit writing direction when native auto-RTL is disabled. */
export function useTextDirection(): Pick<TextStyle, "textAlign" | "writingDirection"> {
  const rtl = isRtlLanguage(useLanguage());
  return { textAlign: rtl ? "right" : "left", writingDirection: rtl ? "rtl" : "ltr" };
}

type Params = Record<string, string | number>;

function lookup(lang: Language, key: string): string | undefined {
  const value = key.split(".").reduce<unknown>((node, part) => (node as Record<string, unknown> | undefined)?.[part], resources[lang]);
  return typeof value === "string" ? value : undefined;
}

/**
 * Translate `key`. `{{name}}` placeholders are filled from `params`.
 * When `params.count` is given, `key_one` is used for 1 and `key_other` otherwise (falling back to `key`).
 * Missing keys fall back to English, then to the key itself, so a gap never shows a blank.
 */
export function t(key: string, params?: Params): string {
  const current = getLanguage();
  let resolved = key;
  if (params && typeof params.count === "number") {
    const suffix = params.count === 1 ? "_one" : "_other";
    if (lookup(current, key + suffix) ?? lookup("en", key + suffix)) resolved = key + suffix;
  }
  const template = lookup(current, resolved) ?? lookup("en", resolved) ?? key;
  if (!params) return template;
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) => (name in params ? String(params[name]) : match));
}
