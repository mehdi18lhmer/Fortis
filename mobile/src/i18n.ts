// Mobile i18n — Arabic (RTL), French, English (ARCHITECTURE.md §15 rule 12).
import { defaultLanguage, isRtl, resources, type Language } from "@fortis/i18n";
import { getLocales } from "expo-localization";
import { I18nManager } from "react-native";

const deviceLanguage = getLocales()[0]?.languageCode as Language | undefined;
export const language: Language = deviceLanguage && deviceLanguage in resources ? deviceLanguage : defaultLanguage;
export const rtl = isRtl(language);

I18nManager.allowRTL(true);
I18nManager.forceRTL(rtl);

/** BCP-47 tag for Intl formatting. Moroccan locales keep Latin digits. */
export const locale = ({ ar: "ar-MA", fr: "fr-MA", en: "en-US" } as const)[language];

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
    if (lookup(language, key + suffix) ?? lookup("en", key + suffix)) resolved = key + suffix;
  }
  const template = lookup(language, resolved) ?? lookup("en", resolved) ?? key;
  if (!params) return template;
  return template.replace(/\{\{(\w+)\}\}/g, (match, name: string) => (name in params ? String(params[name]) : match));
}
