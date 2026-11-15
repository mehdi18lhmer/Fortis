import { describe, expect, it } from "vitest";
import { createMockProvider } from "./providers/mock.js";

describe("mock BOA provider", () => {
  it("returns the same transfer for the same idempotency key", async () => {
    const boa = createMockProvider();
    const request = {
      idempotencyKey: "key-1",
      fromAccountId: "acc_demo",
      toIban: "MA00TEST",
      beneficiaryName: "Yassine",
      amount: { amount: 20_000, currency: "MAD" as const },
    };
    const first = await boa.createTransfer(request);
    const second = await boa.createTransfer(request);
    expect(second).toEqual(first);
    const balance = await boa.getBalance("acc_demo");
    expect(balance.available.amount).toBe(1_254_050 - 20_000);
  });
});
