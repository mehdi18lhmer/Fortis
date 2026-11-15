import { describe, expect, it } from "vitest";
import { buildApp } from "./app.js";

describe("api", () => {
  it("serves enriched transactions from the mock BOA provider", async () => {
    const res = await buildApp().inject({ method: "GET", url: "/v1/me/transactions" });
    expect(res.statusCode).toBe(200);
    expect(res.json()[0].enrichment.merchant).toBe("Marjane");
  });
});
