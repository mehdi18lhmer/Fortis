import { describe, expect, it } from "vitest";
import { buildApp } from "./app.js";

describe("api", () => {
  it("serves enriched transactions from the mock BOA provider is still in testing of the app", async () => {
    const res = await buildApp().inject({ method: "GET", url: "/v1/me/transactions" });
    expect(res.statusCode).toBe(200);
    expect(res.json()[0].enrichment.merchant).toBe("spotify");
  });
});
