import { describe, expect, it } from "vitest";
import { fixtureSubscriptions } from "./__fixtures__/subscriptions";
import { byNextRenewal, dayDiff, isRenewingSoon, matchesQuery, monthlyCost, otherCurrencyCount, recommendationFor, spendSplit, topReview, totalMonthly, usageRatio } from "./selectors";

const now = new Date(2026, 10, 13); // the day the design was drawn
const subs = fixtureSubscriptions(now);
const byId = (id: string) => subs.find((s) => s.id === id)!;

describe("subscription selectors", () => {
  it("matches the design's totals: 534 MAD a month", () => {
    expect(totalMonthly(subs)).toBe(53400);
  });

  it("never adds amounts in another currency into the total", () => {
    const mixed = [...subs, { ...byId("netflix"), id: "nf-eur", price: { amount: 1399, currency: "EUR" as const } }];
    expect(totalMonthly(mixed)).toBe(53400);
    expect(otherCurrencyCount(mixed)).toBe(1);
    expect(spendSplit(mixed).reduce((sum, s) => sum + s.share, 0)).toBe(100);
    expect(spendSplit(mixed).some((s) => s.id === "nf-eur")).toBe(false);
  });

  it("orders renewals like the design: Spotify, Netflix, Adobe, Canva", () => {
    expect(byNextRenewal(subs).map((s) => s.id)).toEqual(["spotify", "netflix", "adobe", "canva"]);
    expect(dayDiff(byId("spotify").nextRenewalAt, now)).toBe(5);
  });

  it("splits spend into shares that add up to 100 (design: 49 / 21 / 18 / 12)", () => {
    const split = spendSplit(subs);
    expect(split.map((s) => [s.label, s.share])).toEqual([
      ["Adobe", 49],
      ["Canva", 21],
      ["Netflix", 18],
      ["Spotify", 12],
    ]);
    expect(split.reduce((sum, s) => sum + s.share, 0)).toBe(100);
    expect(spendSplit([])).toEqual([]);
  });

  it("derives usage and recommendations from the data", () => {
    expect(usageRatio(byId("spotify"))).toBeCloseTo(24 / 30);
    expect(usageRatio(byId("canva"))).toBeCloseTo(2 / 30);
    expect(usageRatio(byId("adobe"))).toBeNull();
    expect(recommendationFor(byId("canva"))).toBe("LOW_USE");
    expect(recommendationFor(byId("spotify"))).toBe("GOOD_USE");
    expect(recommendationFor(byId("adobe"))).toBe("NEEDS_PLAN");
    expect(topReview(subs)?.id).toBe("canva");
  });

  it("flags only renewals within a week as renewing soon", () => {
    expect(subs.filter((s) => isRenewingSoon(s, now)).map((s) => s.id)).toEqual(["spotify"]);
  });

  it("normalises yearly plans to a monthly cost", () => {
    expect(monthlyCost({ ...byId("netflix"), cycle: "YEARLY", price: { amount: 120000, currency: "MAD" } })).toBe(10000);
  });

  it("searches by name, merchant or plan, case-insensitively", () => {
    expect(subs.filter((s) => matchesQuery(s, "PREM")).map((s) => s.id)).toEqual(["spotify"]);
    expect(subs.filter((s) => matchesQuery(s, "  ")).length).toBe(4);
  });
});
