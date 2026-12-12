/** Exact critically damped spring: stable across frame rates and mid-flight retargeting. */
export class Spring {
  v = 0;
  constructor(public x: number) {}
  step(target: number, dt: number): number {
    const omega = 16;
    const elapsed = Math.max(0, dt);
    const offset = this.x - target;
    const carry = this.v + omega * offset;
    const decay = Math.exp(-omega * elapsed);
    this.x = target + (offset + carry * elapsed) * decay;
    this.v = (this.v - omega * carry * elapsed) * decay;
    return this.x;
  }
}

/** Smooth close and reopen with zero velocity at the ends of the blink. */
export function blinkScale(remaining: number, duration: number): number {
  if (remaining <= 0 || remaining >= duration) return 1;
  return 1 - 0.9 * Math.sin(Math.PI * (1 - remaining / duration)) ** 2;
}

/** A periodic cheer with zero velocity at takeoff, landing and the squash boundaries. */
export function cheerMotion(phase: number, height: number): { lift: number; scaleY: number } {
  const p = ((phase % 1) + 1) % 1;
  if (p < 0.75) {
    return { lift: (1 - Math.cos(2 * Math.PI * p / 0.75)) * height / 2, scaleY: 1 };
  }
  return { lift: 0, scaleY: 1 - 0.09 * Math.sin(Math.PI * (p - 0.75) / 0.25) ** 2 };
}

/** A greeting comes in a short burst, then the arm relaxes. Boundaries have zero velocity. */
export function greetingMotion(seconds: number, waveSeconds: number): { lift: number; swing: number } {
  const burst = waveSeconds * 3;
  const period = burst + 3.2;
  const phase = (((seconds + burst / 2) % period) + period) % period;
  if (phase >= burst) return { lift: 0, swing: 0 };
  const lift = Math.sin(Math.PI * phase / burst) ** 2;
  return { lift, swing: Math.sin(2 * Math.PI * phase / waveSeconds) * lift };
}

/** Independent slow rhythms keep the body, gaze and hands from moving like one rigid object. */
export function idleMotion(seconds: number) {
  const turn = Math.PI * 2;
  return {
    breath: Math.sin(seconds * turn / 4.6) * 0.012,
    yaw: Math.sin(seconds * turn / 7.3) * 0.035,
    pitch: Math.sin(seconds * turn / 5.9) * 0.018,
    handR: Math.sin(seconds * turn / 3.9) * 0.018,
    handL: Math.sin(seconds * turn / 4.7 + 0.8) * 0.018,
    gazeX: Math.sin(seconds * turn / 6.2) * 0.06,
    gazeY: Math.sin(seconds * turn / 8.1) * 0.035,
  };
}

/** Full density for small characters, with a GPU pixel budget for large illustrations. */
export function foriRenderSize(size: number, pixelRatio: number): number {
  const density = Math.max(1, pixelRatio);
  const pixels = Math.min(size * Math.min(density, 3), 640);
  return Math.max(1, Math.round(pixels / density));
}
