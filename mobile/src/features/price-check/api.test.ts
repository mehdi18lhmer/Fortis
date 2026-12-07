import { describe, expect, it } from "vitest";
import { canStart, changeText, comparisonText, countryName, officialPriceText, statusText, vatText, type ApiPriceCheck } from "./api";

const t = (key: string, params?: Record<string, string | number>) => (params ? `${key} ${JSON.stringify(params)}` : key);

const price = { plan: "Premium Personnel", amount: "45", currency: "MAD", billingCycle: "MONTHLY", taxTreatment: "UNKNOWN",
  sourceUrl: "https://www.spotify.com/ma-fr/premium/", sourceDomain: "www.spotify.com", retrievedAt: "2026-12-04T10:00:00Z",
  matchesYourPlan: true };

const check = (over: Partial<ApiPriceCheck>): ApiPriceCheck => ({
  status: "DONE", provider: "Spotify", country: "MA", checkedAt: "2026-12-04T10:00:00Z", expiresAt: "2026-12-11T10:00:00Z",
  officialPrices: [price], unverifiedFindings: 0, comparison: null, domainsVersion: "official-domains-v1-draft", ...over,
});

describe("price check labels", () => {
  it("says what state the check is in", () => {
    expect(statusText(check({ status: "NOT_CHECKED", officialPrices: [] }), t)).toBe("priceCheck.notChecked");
    expect(statusText(check({}), t)).toBe("priceCheck.found");
    expect(statusText(check({ officialPrices: [] }), t)).toBe("priceCheck.noneVerified");
    expect(statusText(check({ status: "NOT_SUPPORTED" }), t)).toContain("Spotify");
  });

  it("only lets a check start when none is running or fresh", () => {
    expect(["NOT_CHECKED", "EXPIRED", "FAILED"].every((s) => canStart(s as never))).toBe(true);
    expect(["CHECKING", "DONE", "NOT_SUPPORTED"].some((s) => canStart(s as never))).toBe(false);
  });

  it("formats the official price with its cycle", () => {
    expect(officialPriceText(price, t, "en")).toContain("45.00 MAD");
  });

  it("explains the comparison without guessing why", () => {
    const more = check({ comparison: { result: "YOU_PAY_MORE", yourPlan: "Premium Individual", yourAmount: "49.99", yourCurrency: "MAD",
      yourBillingCycle: "MONTHLY", officialPlan: "Premium Personnel", officialAmount: "45", difference: "4.99" } });
    expect(comparisonText(more, t, "en")).toBe('priceCheck.more {"difference":"4.99 MAD","plan":"Premium Personnel"}');
    expect(comparisonText(check({}), t, "en")).toBeNull();
    const none = check({ comparison: { result: "NO_MATCHING_PLAN", yourPlan: "Premium", yourAmount: "45", yourCurrency: "MAD",
      yourBillingCycle: "MONTHLY", officialPlan: null, officialAmount: null, difference: null } });
    expect(comparisonText(none, t, "en")).toBe("priceCheck.noMatchingPlan");
  });

  it("states an official price change with both prices and dates, or nothing", () => {
    const iso = (value: string) => value.slice(0, 10);
    expect(changeText(check({}), t, "en", iso)).toBeNull();
    const change = { plan: "Premium Personnel", currency: "MAD", billingCycle: "MONTHLY", oldAmount: "45", newAmount: "49",
      sourceUrl: "https://www.spotify.com/ma-fr/premium/", previousCheckedAt: "2026-11-30T05:00:00Z",
      checkedAt: "2026-12-07T05:00:00Z" };
    const up = changeText(check({ latestChange: change }), t, "en", iso)!;
    expect(up).toContain("priceCheck.changedUp");
    expect(up).toContain("45.00 MAD");
    expect(up).toContain("49.00 MAD");
    expect(up).toContain("2026-12-07");
    expect(up).toContain("2026-11-30");
    expect(changeText(check({ latestChange: { ...change, newAmount: "39" } }), t, "en", iso)).toContain("priceCheck.changedDown");
  });
});

describe("country VAT line", () => {
  const vat = { country: "MA", ratePercent: "20", rateKind: "STANDARD" as const, appliesTo: "taux normal",
    sourceUrl: "https://www.tax.gov.ma/tva", sourceDomain: "www.tax.gov.ma", checkedAt: "2026-12-07T05:00:00Z",
    domainsVersion: "official-tax-domains-v1-draft" };
  const day = (iso: string) => iso.slice(0, 10);

  it("shows only the verified rate the server sent, with its kind, source and date", () => {
    expect(vatText(check({ countryVat: vat }), t, "en", day)).toBe(
      'priceCheck.vatStandard {"country":"Morocco","rate":"20","site":"www.tax.gov.ma","date":"2026-12-07"}');
    expect(vatText(check({ countryVat: { ...vat, rateKind: "DIGITAL_SERVICES", ratePercent: "5.5" } }), t, "fr", day))
      .toContain('priceCheck.vatDigital {"country":"Maroc","rate":"5,5"');
  });

  it("says nothing when Fortis has no verified rate", () => {
    expect(vatText(check({}), t, "en", day)).toBeNull();
    expect(vatText(check({ countryVat: null }), t, "en", day)).toBeNull();
  });

  it("falls back to the code for a region the platform cannot name", () => {
    expect(countryName("QQ", "en")).toBe("QQ");
  });
});
