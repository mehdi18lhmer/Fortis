import type { ApiSubscription } from "@fortis/contracts";
import { describe, expect, it } from "vitest";
import { accountHomeSummary, daysFrom, localToday, minorToDecimal, toMinor } from "./accountHome";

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

describe("toMinor", () => {
  it.each([
    ["59.99", 5999],
    ["110.0000", 11000],
    ["0.1", 10],
    ["7", 700],
    ["0.005", 1], // half up
    ["0.0049", 0],
  ])("%s -> %i", (amount, minor) => expect(toMinor(amount)).toBe(minor));

  it.each(["", "abc", "-5.00", "1,299.00", "1e3", "1.23456"])("refuses %j", (amount) => expect(toMinor(amount)).toBeNull());
});

describe("minorToDecimal", () => {
  it.each([[26899, "268.99"], [5, "0.05"], [11000, "110.00"], [0, "0.00"]])("%i -> %s", (minor, text) =>
    expect(minorToDecimal(minor)).toBe(text));
});

describe("account Home summary", () => {
  const today = "2026-12-04";

  it("adds the monthly amounts exactly, in minor units", () => {
    const summary = accountHomeSummary([
      sub({ id: "a", monthlyEquivalent: { amount: "59.99", currency: "MAD" } }),
      sub({ id: "b", monthlyEquivalent: { amount: "99.00", currency: "MAD" } }),
      sub({ id: "c", monthlyEquivalent: { amount: "110.0000", currency: "MAD" } }),
    ], today);
    expect(summary.total).toEqual({ minor: 26899, currency: "MAD" });
    expect(summary.otherCurrencyCount).toBe(0);
  });

  it("never adds two currencies: the main one is totalled, the others only counted", () => {
    const summary = accountHomeSummary([
      sub({ id: "a", monthlyEquivalent: { amount: "10.00", currency: "MAD" } }),
      sub({ id: "b", monthlyEquivalent: { amount: "20.00", currency: "MAD" } }),
      sub({ id: "c", monthlyEquivalent: { amount: "999.00", currency: "EUR" } }),
    ], today);
    expect(summary.total).toEqual({ minor: 3000, currency: "MAD" });
    expect(summary.otherCurrencyCount).toBe(1);
  });

  it("says how many could not be added instead of guessing", () => {
    const summary = accountHomeSummary([sub({ id: "a" }), sub({ id: "b", monthlyEquivalent: null })], today);
    expect(summary.total).toEqual({ minor: 1000, currency: "MAD" });
    expect(summary.notCountedCount).toBe(1);
    expect(accountHomeSummary([sub({ id: "x", monthlyEquivalent: null })], today).total).toBeNull();
  });

  it("leaves out cancelled and expired subscriptions", () => {
    const summary = accountHomeSummary([
      sub({ id: "a", nextRenewal: "2026-12-05" }),
      sub({ id: "b", state: "CANCELLED_CONFIRMED", nextRenewal: "2026-12-06" }),
      sub({ id: "c", state: "EXPIRED" }),
    ], today);
    expect(summary.total).toEqual({ minor: 1000, currency: "MAD" });
    expect(summary.upcoming.map((s) => s.id)).toEqual(["a"]);
    expect(summary.activeCount).toBe(1);
  });

  it("lists the next renewals from today on, soonest first, at most three", () => {
    const summary = accountHomeSummary([
      sub({ id: "late", nextRenewal: "2026-12-21" }),
      sub({ id: "past", nextRenewal: "2026-12-01" }),
      sub({ id: "today", nextRenewal: "2026-12-04" }),
      sub({ id: "none" }),
      sub({ id: "soon", nextRenewal: "2026-12-05" }),
      sub({ id: "later", nextRenewal: "2026-12-10" }),
    ], today);
    expect(summary.upcoming.map((s) => s.id)).toEqual(["today", "soon", "later"]);
  });

  it("counts whole days between local dates, across months and DST changes", () => {
    expect(daysFrom("2026-12-04", "2026-12-04")).toBe(0);
    expect(daysFrom("2026-12-04", "2026-12-05")).toBe(1);
    expect(daysFrom("2026-12-30", "2027-01-02")).toBe(3);
    expect(daysFrom("2026-03-28", "2026-03-30")).toBe(2); // across a DST switch
    expect(daysFrom("2026-12-04", "2026-12-01")).toBe(-3);
  });

  it("formats today as a local date", () => {
    expect(localToday(new Date(2026, 0, 5, 23, 59))).toBe("2026-01-05");
  });
});
