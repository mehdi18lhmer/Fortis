import { describe, expect, it } from "vitest";
import { canStart, comparisonText, officialPriceText, statusText, type ApiPriceCheck } from "./api";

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
});
