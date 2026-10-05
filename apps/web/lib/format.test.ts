import { describe, expect, it } from "vitest";
import { formatDecimal, formatInt, parseAmount } from "./format";

describe("format", () => {
  it("groups thousands with spaces", () => {
    expect(formatInt(12480)).toBe("12 480");
    expect(formatInt(120000)).toBe("120 000");
    expect(formatDecimal(5425)).toBe("5 425,00");
    expect(formatDecimal(0.92)).toBe("0,92");
  });

  it("parses French and English decimals", () => {
    expect(parseAmount("1 000,50")).toBe(1000.5);
    expect(parseAmount("500")).toBe(500);
    expect(parseAmount("abc")).toBeNaN();
    expect(parseAmount("")).toBeNaN();
  });
});
