import { describe, expect, it } from "vitest";
import { classify } from "./index.js";

describe("transaction classification", () => {
  it("enriches the spec example", async () => {
    const tx = await classify({
      id: "tx_1",
      accountId: "acc_demo",
      rawDescription: "MARJANE MARKET 21993 CASA",
      amount: { amount: 45_620, currency: "MAD" },
      direction: "DEBIT",
      bookedAt: "2026-10-01T18:12:00Z",
    });
    expect(tx.enrichment).toEqual({ merchant: "Marjane", category: "Groceries", location: "Casablanca" });
  });
});
