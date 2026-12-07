// The rating slider's maths, kept apart from the screen so it can be tested.

/** The slider has five steps: Not helpful … Really helpful. */
export const RATING_STEPS = 5;

/**
 * The step (1…RATING_STEPS) nearest to a finger `x` points from the start of a track `width` wide.
 * In right-to-left languages the track runs the other way, so the first step is on the right.
 */
export function stepAt(x: number, width: number, rtl = false): number {
  if (!(width > 0) || !Number.isFinite(x)) return 1;
  const ratio = Math.max(0, Math.min(1, x / width));
  const step = Math.round(ratio * (RATING_STEPS - 1)) + 1;
  return rtl ? RATING_STEPS + 1 - step : step;
}
