import { defaultLanguage, resources, type Language } from "@fortis/i18n";

export const LANGUAGE_KEY = "fortis.language.v1";
export const LANGUAGES: readonly { code: Language; native: string }[] = [
  { code: "en", native: "English" },
  { code: "fr", native: "Français" },
  { code: "ar", native: "العربية" },
];

export function isLanguage(value: unknown): value is Language {
  return typeof value === "string" && Object.hasOwn(resources, value);
}

interface Storage {
  getItem(key: string): Promise<string | null>;
  setItem(key: string, value: string): Promise<unknown>;
}

/** Device preference, independent of the signed-in account. Never resets a session or navigation. */
export function createLanguageStore(storage: Storage, deviceLanguage: unknown) {
  let current = isLanguage(deviceLanguage) ? deviceLanguage : defaultLanguage;
  let ready = false;
  let revision = 0;
  let restoring: Promise<void> | undefined;
  let writing: Promise<unknown> = Promise.resolve();
  const listeners = new Set<() => void>();
  const emit = () => listeners.forEach((listener) => listener());

  return {
    getLanguage: () => current,
    isReady: () => ready,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    initialize(): Promise<void> {
      if (restoring) return restoring;
      const startedAt = revision;
      restoring = (async () => {
        try {
          const saved = await storage.getItem(LANGUAGE_KEY);
          // A selection made while storage was loading always wins over the old saved preference.
          if (revision === startedAt && isLanguage(saved)) current = saved;
        } catch {
          // Offline/unavailable storage must not block opening the app in the device language.
        } finally {
          ready = true;
          emit();
        }
      })();
      return restoring;
    },
    async setLanguage(language: Language): Promise<void> {
      if (!isLanguage(language)) return;
      revision++;
      current = language;
      emit();
      // Serialize rapid choices so the last choice also wins after the next launch.
      // A failed write can be retried, including by choosing the same language again.
      writing = writing.catch(() => {}).then(() => storage.setItem(LANGUAGE_KEY, language));
      await writing;
    },
  };
}
