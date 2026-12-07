// What the person says they pay for (Setup 3). A user-declared preference, not evidence of any
// subscription (ARCHITECTURE.md §12 "optional … interests", §19.7). It only tells discovery what to look
// for first.
//
// TEMPORARY DEFAULT (§20 "Interest relevance formula"): this list lives on the phone until the
// preferences API exists; the backend will own and version the category mapping.
import type { IconName } from "../../components/Icon";

export const INTERESTS = ["streaming", "music", "design", "gaming", "cloud", "fitness", "telecom", "learning", "news", "software"] as const;

export type Interest = (typeof INTERESTS)[number];

export const INTEREST_ICONS: Record<Interest, IconName> = {
  streaming: "tv",
  music: "music",
  design: "palette",
  gaming: "gamepad",
  cloud: "cloud",
  fitness: "dumbbell",
  telecom: "wifi",
  learning: "book",
  news: "news",
  software: "code",
};

/** Adds or removes `key`, keeping the list in the screen's order and free of duplicates or unknown keys. */
export function toggleInterest(selected: readonly Interest[], key: Interest): Interest[] {
  const next = new Set(selected);
  if (next.has(key)) next.delete(key);
  else next.add(key);
  return INTERESTS.filter((k) => next.has(k));
}
