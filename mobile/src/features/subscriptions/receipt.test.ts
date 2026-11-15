import { describe, expect, it } from "vitest";
import { isComplete, parseReceipt } from "./receipt";

describe("parseReceipt", () => {
  it("reads the design's Canva receipt", () => {
    const draft = parseReceipt(
      "Your Canva Pro subscription has renewed. Your monthly payment is 110 MAD. Your next renewal date is December 21, 2026.",
    );
    expect(draft).toEqual({
      merchant: "Canva",
      plan: "Pro",
      price: { amount: 11000, currency: "MAD" },
      cycle: "MONTHLY",
      nextRenewalAt: "2026-12-21",
    });
    expect(isComplete(draft)).toBe(true);
  });

  it("handles French receipts, comma decimals and dirham aliases", () => {
    const draft = parseReceipt("Votre abonnement Netflix Standard est renouvelé : 99,50 DH par mois. Prochaine échéance le 27 novembre 2026.");
    expect(draft.merchant).toBe("Netflix");
    expect(draft.plan).toBe("Standard");
    expect(draft.price).toEqual({ amount: 9950, currency: "MAD" });
    expect(draft.cycle).toBe("MONTHLY");
    expect(draft.nextRenewalAt).toBe("2026-11-27");
  });

  it("reads yearly plans, currency-first amounts and thousands separators", () => {
    const draft = parseReceipt("Adobe Creative Cloud — annual plan. Total charged: € 1,199.88. Renews on 2027-01-05.");
    expect(draft.merchant).toBe("Adobe");
    expect(draft.price).toEqual({ amount: 119988, currency: "EUR" });
    expect(draft.cycle).toBe("YEARLY");
    expect(draft.nextRenewalAt).toBe("2027-01-05");
  });

  it("prefers the renewal date over other dates in the text", () => {
    const draft = parseReceipt("Paid on 01/11/2026. Spotify Premium 65 MAD / month. Next billing date: 18/12/2026.");
    expect(draft.nextRenewalAt).toBe("2026-12-18");
  });

  it("finds unknown merchants from the sentence shape", () => {
    expect(parseReceipt("Your Acme Cloud subscription costs 40 USD per month.").merchant).toBe("Acme Cloud");
  });

  it("rejects impossible dates instead of rolling them over", () => {
    expect(parseReceipt("Canva renews on February 30, 2027.").nextRenewalAt).toBeUndefined();
  });

  it("returns an empty, incomplete draft for empty text", () => {
    expect(parseReceipt("   ")).toEqual({});
    expect(isComplete(parseReceipt("Thanks for your order"))).toBe(false);
  });
});
