// Small text helpers for Fori's full-screen moments. Pure functions, so they are unit-tested.

/** Call length as "0:07", "1:42", "12:05". Negative or broken input shows "0:00". */
export function callClock(seconds: number): string {
  const s = Number.isFinite(seconds) && seconds > 0 ? Math.floor(seconds) : 0;
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
}

/** Splits a title on *stars*: "Get *twice* as fast" → plain, italic, plain. A lone star stays as text. */
export function emphasisParts(text: string): { text: string; italic: boolean }[] {
  const parts = text.split("*");
  // An even number of parts means an unmatched star: keep the last star as plain text.
  if (parts.length % 2 === 0) {
    const tail = parts.pop() ?? "";
    parts[parts.length - 1] += `*${tail}`;
  }
  return parts.map((part, i) => ({ text: part, italic: i % 2 === 1 })).filter(p => p.text !== "");
}
