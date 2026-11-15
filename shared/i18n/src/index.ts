// Shared translations — Arabic (RTL), French, English (ARCHITECTURE.md §2.3, §15 rule 12).

import ar from "./locales/ar.json";
import en from "./locales/en.json";
import fr from "./locales/fr.json";

export type Language = "ar" | "fr" | "en";

export const resources = { ar, fr, en } as const;
export const defaultLanguage: Language = "fr";

export function isRtl(language: Language): boolean {
  return language === "ar";
}
