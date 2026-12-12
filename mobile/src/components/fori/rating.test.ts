import { describe, expect, it } from "vitest";
import { RATING_STEPS, stepAt } from "./rating";

describe("stepAt", () => {
  it("maps the ends of the track to the first and last step", () => {
    expect(stepAt(0, 300)).toBe(1);
    expect(stepAt(300, 300)).toBe(RATING_STEPS);
  });

  it("snaps to the nearest step", () => {
    expect(stepAt(70, 300)).toBe(2); // 0.23 → step 2 (0.25)
    expect(stepAt(150, 300)).toBe(3);
    expect(stepAt(230, 300)).toBe(4);
  });

  it("clamps a finger outside the track", () => {
    expect(stepAt(-40, 300)).toBe(1);
    expect(stepAt(900, 300)).toBe(RATING_STEPS);
  });

  it("runs the other way in right-to-left languages", () => {
    expect(stepAt(0, 300, true)).toBe(RATING_STEPS);
    expect(stepAt(300, 300, true)).toBe(1);
  });

  it("stays on the first step before the track is measured", () => {
    expect(stepAt(120, 0)).toBe(1);
    expect(stepAt(Number.NaN, 300)).toBe(1);
  });
});
