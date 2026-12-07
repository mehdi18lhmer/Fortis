import { describe, expect, it } from "vitest";
import { callClock, emphasisParts } from "./format";

describe("callClock", () => {
  it("shows minutes and two-digit seconds", () => {
    expect(callClock(0)).toBe("0:00");
    expect(callClock(7)).toBe("0:07");
    expect(callClock(102)).toBe("1:42");
    expect(callClock(725)).toBe("12:05");
  });
  it("treats broken input as zero", () => {
    expect(callClock(-5)).toBe("0:00");
    expect(callClock(Number.NaN)).toBe("0:00");
    expect(callClock(Number.POSITIVE_INFINITY)).toBe("0:00");
    expect(callClock(9.9)).toBe("0:09");
  });
});

describe("emphasisParts", () => {
  it("marks words between stars as italic", () => {
    expect(emphasisParts("Get what you want *twice* as fast.")).toEqual([
      { text: "Get what you want ", italic: false },
      { text: "twice", italic: true },
      { text: " as fast.", italic: false },
    ]);
  });
  it("handles an emphasis at the start and line breaks", () => {
    expect(emphasisParts("Less guessing.\n*More* clarity.")).toEqual([
      { text: "Less guessing.\n", italic: false },
      { text: "More", italic: true },
      { text: " clarity.", italic: false },
    ]);
  });
  it("leaves text without stars alone", () => {
    expect(emphasisParts("حيرة أقل.\nوضوح أكثر.")).toEqual([{ text: "حيرة أقل.\nوضوح أكثر.", italic: false }]);
  });
  it("keeps an unmatched star as plain text", () => {
    expect(emphasisParts("5 * 3 apps")).toEqual([{ text: "5 * 3 apps", italic: false }]);
    expect(emphasisParts("a *b* c * d")).toEqual([
      { text: "a ", italic: false },
      { text: "b", italic: true },
      { text: " c * d", italic: false },
    ]);
  });
});
