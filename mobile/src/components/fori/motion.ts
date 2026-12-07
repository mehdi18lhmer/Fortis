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
