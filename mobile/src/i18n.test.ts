import { afterEach, describe, expect, it, vi } from "vitest";
import { readdirSync, readFileSync } from "node:fs";
import { dirname, join, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { resources } from "@fortis/i18n";

vi.mock("@react-native-async-storage/async-storage", () => ({
  default: { getItem: async () => null, setItem: async () => {} },
}));
vi.mock("expo-localization", () => ({ getLocales: () => [{ languageCode: "en" }] }));
vi.mock("react-native", () => ({ I18nManager: { allowRTL: vi.fn(), forceRTL: vi.fn() } }));

import { getLanguage, getLocale, initializeLanguage, isRtlLanguage, setLanguage, t } from "./i18n";
import { formatMonthYear, formatMoney } from "./lib/format";

afterEach(async () => { await setLanguage("en"); });

describe("app translations", () => {
  it("has the same nonempty translation keys in English, French and Arabic", () => {
    const flatten = (node: object, prefix = ""): Record<string, string> => Object.fromEntries(
      Object.entries(node).flatMap(([key, value]) => typeof value === "string"
        ? [[prefix + key, value]] : Object.entries(flatten(value, prefix + key + "."))),
    );
    const english = flatten(resources.en);
    for (const resource of [resources.fr, resources.ar]) {
      const translated = flatten(resource);
      expect(Object.keys(translated).sort()).toEqual(Object.keys(english).sort());
      expect(Object.values(translated).every(value => value.trim().length > 0)).toBe(true);
    }
  });

  it("has English text for every key the screens ask for", () => {
    // A missing key shows its raw name on screen (e.g. "connect.forward.enable"), so catch it here.
    const root = dirname(dirname(fileURLToPath(import.meta.url))) + sep;
    const files = ["app", "src"].flatMap(dir => readdirSync(join(root, dir), { recursive: true, encoding: "utf8" })
      .filter(file => /\.tsx?$/.test(file) && !/\.test\.tsx?$/.test(file))
      .map(file => join(root, dir, file)));
    const english = (key: string) => key.split(".").reduce<unknown>(
      (node, part) => (node as Record<string, unknown> | undefined)?.[part], resources.en);
    const missing = files.flatMap(file => [...readFileSync(file, "utf8").matchAll(/\bt\(\s*"([\w.]+)"/g)]
      .map(match => match[1])
      .filter(key => [key, key + "_one", key + "_other"].every(candidate => typeof english(candidate) !== "string"))
      .map(key => `${file.slice(root.length)}: ${key}`));
    expect(files.length).toBeGreaterThan(20);
    expect(missing).toEqual([]);
  });

  it("switches all app labels and layout direction without restarting", async () => {
    await initializeLanguage();
    await setLanguage("fr");
    expect(t("profile.language")).toBe("Langue");
    expect(t("insights.whereMoney")).toBe(resources.fr.insights.whereMoney);
    expect(isRtlLanguage()).toBe(false);
    await setLanguage("ar");
    expect(t("profile.language")).toBe("اللغة");
    expect(t("insights.whereMoney")).toBe(resources.ar.insights.whereMoney);
    expect(isRtlLanguage()).toBe(true);
    await setLanguage("en");
    expect(t("profile.language")).toBe("Language");
    expect(isRtlLanguage()).toBe(false);
  });

  it("formats money and dates using the newly chosen language", async () => {
    for (const language of ["en", "fr", "ar"] as const) {
      await setLanguage(language);
      const locale = getLocale();
      expect(formatMonthYear(new Date(2026, 11, 7))).toBe(
        new Intl.DateTimeFormat(locale, { month: "short", year: "numeric" }).format(new Date(2026, 11, 7)),
      );
      expect(formatMoney({ amount: 12345, currency: "MAD" })).toBe(
        new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(123.45) + " MAD",
      );
    }
  });

  it("keeps parameter substitution and missing-key fallback working in every language", async () => {
    for (const language of ["en", "fr", "ar"] as const) {
      await setLanguage(language);
      expect(t("profile.version", { version: "1.2.3" })).toContain("1.2.3");
      expect(t("missing.translation")).toBe("missing.translation");
    }
    await setLanguage("constructor" as "en");
    expect(getLanguage()).toBe("ar");
  });
});
