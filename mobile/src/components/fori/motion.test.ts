import { describe, expect, it } from "vitest";
import { blinkScale, Spring } from "./motion";

describe("Fori motion", () => {
  it("settles consistently at 30, 60 and 120 fps without overshoot", () => {
    const positions = [30, 60, 120].map(fps => {
      const spring = new Spring(0);
      for (let frame = 0; frame < fps; frame++) {
        spring.step(1, 1 / fps);
        expect(spring.x).toBeGreaterThanOrEqual(0);
        expect(spring.x).toBeLessThanOrEqual(1);
      }
      return spring.x;
    });
    expect(positions[0]).toBeCloseTo(positions[2]!, 10);
    expect(positions[1]).toBeCloseTo(1, 4);
  });
  it("keeps position and velocity continuous when the target reverses", () => {
    const spring = new Spring(0);
    spring.step(1, 0.1);
    const before = spring.x;
    spring.step(-1, 0.000001);
    expect(Math.abs(spring.x - before)).toBeLessThan(0.0001);
    expect(Number.isFinite(spring.step(-1, 2))).toBe(true);
  });
  it("closes and reopens progressively instead of snapping", () => {
    expect(blinkScale(0.12, 0.12)).toBe(1);
    expect(blinkScale(0.09, 0.12)).toBeCloseTo(0.55);
    expect(blinkScale(0.06, 0.12)).toBeCloseTo(0.1);
    expect(blinkScale(0.03, 0.12)).toBeCloseTo(0.55);
    expect(blinkScale(0, 0.12)).toBe(1);
  });
});
