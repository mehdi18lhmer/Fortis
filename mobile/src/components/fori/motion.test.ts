import { describe, expect, it } from "vitest";
import { blinkScale, cheerMotion, foriRenderSize, greetingMotion, idleMotion, Spring } from "./motion";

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

describe("Fori natural movement", () => {
  it("starts with the raised greeting, then rests between waving bursts", () => {
    expect(greetingMotion(0, 1.2).lift).toBeCloseTo(1);
    expect(greetingMotion(0, 1.2).swing).toBeCloseTo(0);
    expect(greetingMotion(3, 1.2)).toEqual({ lift: 0, swing: 0 });
    for (let t = 0; t < 20; t += 0.01) {
      const wave = greetingMotion(t, 1.2);
      expect(wave.lift).toBeGreaterThanOrEqual(0);
      expect(wave.lift).toBeLessThanOrEqual(1);
      expect(Math.abs(wave.swing)).toBeLessThanOrEqual(1);
    }
  });

  it("does not snap when a greeting starts, ends, or its cycle repeats", () => {
    const epsilon = 0.00001;
    for (const boundary of [-1.8, 1.8, 5]) {
      const before = greetingMotion(boundary - epsilon, 1.2);
      const at = greetingMotion(boundary, 1.2);
      const after = greetingMotion(boundary + epsilon, 1.2);
      expect(Math.abs((at.lift - before.lift) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((after.lift - at.lift) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((at.swing - before.swing) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((after.swing - at.swing) / epsilon)).toBeLessThan(0.001);
    }
  });

  it("keeps breathing and secondary motion subtle and continuous", () => {
    for (let t = 0; t < 60; t += 0.1) {
      const before = idleMotion(t);
      const after = idleMotion(t + 1 / 120);
      expect(Math.abs(before.breath)).toBeLessThanOrEqual(0.012);
      expect(Math.abs(before.yaw)).toBeLessThanOrEqual(0.035);
      expect(Math.abs(before.pitch)).toBeLessThanOrEqual(0.018);
      for (const key of Object.keys(before) as (keyof typeof before)[]) {
        expect(Math.abs(after[key] - before[key])).toBeLessThan(0.001);
      }
    }
  });

  it("keeps small figures sharp and large illustrations within the GPU pixel budget", () => {
    expect(foriRenderSize(84, 3)).toBe(84);
    expect(foriRenderSize(192, 3)).toBe(192);
    expect(foriRenderSize(480, 3) * 3).toBeLessThanOrEqual(641);
    expect(foriRenderSize(192, 2)).toBe(192);
    expect(foriRenderSize(0, 3)).toBe(1);
  });
});


describe("Fori cheer continuity", () => {
  it("has no position or velocity snap at takeoff, landing or loop reset", () => {
    const epsilon = 0.00001;
    for (const boundary of [0, 0.75, 1]) {
      const before = cheerMotion(boundary - epsilon, 0.22);
      const at = cheerMotion(boundary, 0.22);
      const after = cheerMotion(boundary + epsilon, 0.22);
      expect(Math.abs((at.lift - before.lift) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((after.lift - at.lift) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((at.scaleY - before.scaleY) / epsilon)).toBeLessThan(0.001);
      expect(Math.abs((after.scaleY - at.scaleY) / epsilon)).toBeLessThan(0.001);
    }
  });
  it("keeps the bounce bounded throughout the loop", () => {
    for (let i = 0; i <= 1000; i++) {
      const motion = cheerMotion(i / 1000, 0.22);
      expect(motion.lift).toBeGreaterThanOrEqual(0);
      expect(motion.lift).toBeLessThanOrEqual(0.22);
      expect(motion.scaleY).toBeGreaterThanOrEqual(0.91);
      expect(motion.scaleY).toBeLessThanOrEqual(1);
    }
  });
});
