import { describe, expect, it, vi } from "vitest";
import { createLanguageStore, isLanguage, LANGUAGE_KEY } from "./language";

function memoryStorage(initial: string | null = null) {
  let saved = initial;
  return {
    getItem: vi.fn(async () => saved),
    setItem: vi.fn(async (_key: string, value: string) => { saved = value; }),
  };
}

describe("language preference", () => {
  it("uses the device language initially, or French for an unsupported device", () => {
    expect(createLanguageStore(memoryStorage(), "ar").getLanguage()).toBe("ar");
    expect(createLanguageStore(memoryStorage(), "en").getLanguage()).toBe("en");
    expect(createLanguageStore(memoryStorage(), "es").getLanguage()).toBe("fr");
  });

  it("restores a saved choice before marking startup ready, once per launch", async () => {
    const storage = memoryStorage("fr");
    const store = createLanguageStore(storage, "en");
    expect(store.isReady()).toBe(false);
    await Promise.all([store.initialize(), store.initialize()]);
    expect(store.getLanguage()).toBe("fr");
    expect(store.isReady()).toBe(true);
    expect(storage.getItem).toHaveBeenCalledExactlyOnceWith(LANGUAGE_KEY);
  });

  it.each([null, "es", "constructor", "__proto__", '{"language":"ar"}'])
  ("ignores an unsupported or invalid stored value: %s", async (saved) => {
    const store = createLanguageStore(memoryStorage(saved), "en");
    await store.initialize();
    expect(store.getLanguage()).toBe("en");
    expect(isLanguage(saved)).toBe(false);
  });

  it("opens even if storage is unavailable", async () => {
    const storage = memoryStorage();
    storage.getItem.mockRejectedValueOnce(new Error("storage unavailable"));
    const store = createLanguageStore(storage, "ar");
    await store.initialize();
    expect(store.getLanguage()).toBe("ar");
    expect(store.isReady()).toBe(true);
  });

  it("updates listeners immediately and remembers the preference on a fresh launch", async () => {
    const storage = memoryStorage();
    const store = createLanguageStore(storage, "en");
    const listener = vi.fn();
    const unsubscribe = store.subscribe(listener);
    const saving = store.setLanguage("ar");
    expect(store.getLanguage()).toBe("ar");
    expect(listener).toHaveBeenCalledOnce();
    await saving;
    unsubscribe();
    await store.setLanguage("fr");
    expect(listener).toHaveBeenCalledOnce();
    const nextLaunch = createLanguageStore(storage, "en");
    await nextLaunch.initialize();
    expect(nextLaunch.getLanguage()).toBe("fr");
  });

  it("keeps a new choice when an older storage read finishes late", async () => {
    let finish!: (value: string) => void;
    const storage = memoryStorage();
    storage.getItem.mockImplementation(() => new Promise(resolve => { finish = resolve; }));
    const store = createLanguageStore(storage, "en");
    const loading = store.initialize();
    await store.setLanguage("ar");
    finish("fr");
    await loading;
    expect(store.getLanguage()).toBe("ar");
  });

  it("serializes rapid choices so the final selection survives a restart", async () => {
    const storage = memoryStorage();
    const store = createLanguageStore(storage, "en");
    await Promise.all([store.setLanguage("ar"), store.setLanguage("fr"), store.setLanguage("en")]);
    expect(storage.setItem.mock.calls.map(([, value]) => value)).toEqual(["ar", "fr", "en"]);
    const nextLaunch = createLanguageStore(storage, "fr");
    await nextLaunch.initialize();
    expect(nextLaunch.getLanguage()).toBe("en");
  });

  it("reports a failed save and allows the same choice to be retried", async () => {
    const storage = memoryStorage();
    storage.setItem.mockRejectedValueOnce(new Error("disk full"));
    const store = createLanguageStore(storage, "en");
    await expect(store.setLanguage("ar")).rejects.toThrow("disk full");
    await expect(store.setLanguage("ar")).resolves.toBeUndefined();
    const nextLaunch = createLanguageStore(storage, "en");
    await nextLaunch.initialize();
    expect(nextLaunch.getLanguage()).toBe("ar");
  });
});
