import type { ApiSubscription } from "@fortis/contracts";
import { describe, expect, it } from "vitest";
import { accountInsights, percentShares } from "./accountInsights";

const sub = (over: Partial<ApiSubscription> & { id: string }): ApiSubscription => ({
  merchant: `Synthetic ${over.id}`,
  plan: null,
  price: { amount: "10.00", currency: "MAD", billingCycle: "MONTHLY" },
  monthlyEquivalent: { amount: "10.00", currency: "MAD" },
  nextRenewal: null,
  nextRenewalBasis: null,
  state: "LIKELY",
  evidenceCount: 1,
  lastVerifiedAt: null,
  nextReminder: null,
  usageCoverage: "NONE_CONNECTED",
  ...over,
});
const mad = (amount: string) => ({ amount, currency: "MAD" });
const today = "2026-12-04";

describe("percentShares", () => {
  it("always adds up to exactly 100", () => {
    expect(percentShares([1, 1, 1])).toEqual([34, 33, 33]);
    expect(percentShares([5999, 9900, 11000])).toEqual([22, 37, 41]);
    for (const minors of [[1, 2], [7, 7, 7, 7, 7, 7], [1, 999_999], [3333, 3333, 3334]]) {
      expect(percentShares(minors).reduce((a, b) => a + b, 0)).toBe(100);
    }
  });

  it("is all zeros when there is nothing to split", () => {
    expect(percentShares([])).toEqual([]);
    expect(percentShares([0, 0])).toEqual([0, 0]);
  });
});

describe("account insights", () => {
  it("splits the main-currency monthly spend, biggest first, exactly", () => {
    const result = accountInsights([
      sub({ id: "spotify", merchant: "Spotify", monthlyEquivalent: mad("59.99"), nextRenewal: "2026-12-05" }),
      sub({ id: "netflix", merchant: "Netflix", monthlyEquivalent: mad("99.00"), nextRenewal: "2026-12-10" }),
      sub({ id: "canva", merchant: "Canva", monthlyEquivalent: mad("110.00"), nextRenewal: "2026-12-21" }),
    ], today);

    expect(result.monthly).toEqual({ amount: "268.99", currency: "MAD" });
    expect(result.yearly).toBe("3227.88");
    expect(result.slices.map((s) => [s.label, s.amount, s.share])).toEqual([
      ["Canva", "110.00", 41],
      ["Netflix", "99.00", 37],
      ["Spotify", "59.99", 22],
    ]);
    expect(result.activeCount).toBe(3);
    expect(result.nextRenewalDays).toBe(1);
  });

  it("never adds other currencies, ended subscriptions or unknown amounts", () => {
    const result = accountInsights([
      sub({ id: "a", monthlyEquivalent: mad("20.00") }),
      sub({ id: "b", monthlyEquivalent: mad("30.00") }),
      sub({ id: "eur", monthlyEquivalent: { amount: "9.99", currency: "EUR" } }),
      sub({ id: "unknown", monthlyEquivalent: null }),
      sub({ id: "ended", monthlyEquivalent: mad("500.00"), state: "CANCELLED_CONFIRMED" }),
    ], today);

    expect(result.monthly).toEqual({ amount: "50.00", currency: "MAD" });
    expect(result.slices.map((s) => s.id)).toEqual(["b", "a"]);
    expect(result.otherCurrencyCount).toBe(1);
    expect(result.notCountedCount).toBe(1);
    expect(result.activeCount).toBe(4);
  });

  it("has no total and no next renewal when nothing is known", () => {
    const result = accountInsights([sub({ id: "x", monthlyEquivalent: null, nextRenewal: "2026-11-01" })], today);
    expect(result.monthly).toBeNull();
    expect(result.yearly).toBeNull();
    expect(result.slices).toEqual([]);
    expect(result.nextRenewalDays).toBeNull(); // a past date is not "the next renewal"
  });
});
