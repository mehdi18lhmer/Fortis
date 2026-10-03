// Mobile i18n — Arabic (RTL), French, English (ARCHITECTURE.md §15 rule 12).
import { defaultLanguage, isRtl, resources, type Language } from "@fortis/i18n";
import { getLocales } from "expo-localization";
import { I18nManager } from "react-native";

const deviceLanguage = getLocales()[0]?.languageCode as Language | undefined;
export const language: Language = deviceLanguage && deviceLanguage in resources ? deviceLanguage : defaultLanguage;

I18nManager.allowRTL(true);
I18nManager.forceRTL(isRtl(language));

export function t(key: string): string {
  const value = key.split(".").reduce<unknown>((node, part) => (node as Record<string, unknown>)?.[part], resources[language]);
  return typeof value === "string" ? value : key;
}
