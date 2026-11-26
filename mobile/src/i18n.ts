// Mobile i18n — Arabic (RTL), French, English (ARCHITECTURE.md §15 rule 12).
//
// The language starts from the device and can be changed at runtime (setup step 1, Settings). Screens that
// can be on screen during a change call useLanguage() so they re-render; the root layout applies the
// writing direction (`direction: rtl`) so Arabic flips the layout immediately, without a restart.
import { defaultLanguage, isRtl, resources, type Language } from "@fortis/i18n";
import { getLocales } from "expo-localization";
import { useSyncExternalStore } from "react";
import { I18nManager } from "react-native";

export type { Language } from "@fortis/i18n";

const deviceLanguage = getLocales()[0]?.languageCode as Language | undefined;
let current: Language = deviceLanguage && deviceLanguage in resources ? deviceLanguage : defaultLanguage;

// Native RTL follows the device language at launch. Runtime changes flip layout through the root view's
// `direction` instead, so physical left/right never get swapped behind the app's back.
I18nManager.allowRTL(true);
I18nManager.forceRTL(isRtl(current));

const listeners = new Set<() => void>();

export function getLanguage(): Language {
  return current;
}

export function isRtlLanguage(language: Language = current): boolean {
  return isRtl(language);
}

/** BCP-47 tag for Intl formatting. Moroccan locales keep Latin digits. */
export function getLocale(language: Language = current): string {
  return ({ ar: "ar-MA", fr: "fr-MA", en: "en-US" } as const)[language];
}

export function setLanguage(language: Language): void {
  if (language === current || !(language in resources)) return;
  current = language;
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

/** The current language; re-renders the caller when it changes. */
export function useLanguage(): Language {
  return useSyncExternalStore(subscribe, getLanguage, getLanguage);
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
  let resolved = key;
  if (params && typeof params.count === "number") {
    const suffix = params.count === 1 ? "_one" : "_other";
    if (lookup(current, key + suffix) ?? lookup("en", key + suffix)) resolved = key + suffix;
  }
  const template = lookup(current, resolved) ?? lookup("en", resolved) ?? key;
  if (!params) return template;
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) => (name in params ? String(params[name]) : match));
}
