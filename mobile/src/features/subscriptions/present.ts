// Presentation helpers: merchant tile colours and localized labels for a subscription.
import type { Subscription, SubscriptionCategory, UsageSurface } from "@fortis/contracts";
import { t } from "../../i18n";
import { cycleLabel, daysUntil, formatDay, formatMoney, formatWhen } from "../../lib/format";
import { colors } from "../../theme";
import { BRAND_LOGOS, type BrandPath } from "./brandLogos";
import { activeDays, recommendationFor } from "./selectors";

export interface Tile {
  letter: string;
  bg: string;
  fg: string;
  /** Brand logo path (24×24) drawn instead of the letter. */
  logo?: string;
  logoPaths?: readonly BrandPath[];
  logoViewBox?: string;
  /** Two-stop diagonal background, used instead of `bg`. */
  gradient?: readonly [string, string];
}

/** Brands without a logo in Simple Icons get a tile in their own colours. */
const BRAND_TILES: Record<string, (sub: { name?: string }) => Tile> = {
  canva: () => ({ letter: "C", bg: "#7D2AE8", fg: colors.white, gradient: ["#00C4CC", "#7D2AE8"] }),
  adobe: (sub) =>
    /photoshop/i.test(sub.name ?? "")
      ? { letter: "Ps", bg: "#001E36", fg: "#31A8FF" }
      : { letter: "A", bg: "#FA0F00", fg: colors.white },
};

const PALETTE: Omit<Tile, "letter">[] = [
  { bg: colors.primary, fg: colors.white },
  { bg: colors.slate, fg: colors.white },
  { bg: colors.ink, fg: colors.white },
  { bg: colors.primaryTint, fg: colors.primary },
  { bg: colors.navy, fg: colors.white },
];

const BRAND_ALIASES: Record<string, string> = {
    googleone: "google", googleworkspace: "google", googledrive: "google",
    applemusic: "apple", appletv: "apple", appletvplus: "apple", appleone: "apple",
    microsoft365: "microsoft", office365: "microsoft", xboxgamepass: "microsoft",
    gmail: "gmail", youtubepremium: "youtube",
  };

/** The tile that stands for a merchant: its real logo when we have one, otherwise a lettered tile. */
export function tileFor(sub: Pick<Subscription, "merchant"> & { name?: string }): Tile {
  const key = sub.merchant.toLowerCase().replace(/[^a-z0-9]/g, "");
  const letter = sub.merchant.charAt(0).toUpperCase() || "?";
  const logo = BRAND_LOGOS[BRAND_ALIASES[key] ?? key];
  if (logo) return { letter, bg: logo.bg, fg: logo.fg, logo: logo.path, logoPaths: logo.paths, logoViewBox: logo.viewBox };
  const brand = BRAND_TILES[key];
  if (brand) return brand(sub);
  const hash = [...key].reduce((h, c) => (h * 31 + c.charCodeAt(0)) >>> 0, 7);
  return { letter, ...PALETTE[hash % PALETTE.length]! };
}

export function categoryLabel(category: SubscriptionCategory): string {
  return t(`category.${category.toLowerCase()}`);
}

export function reviewLabel(sub: Subscription): string | null {
  if (sub.review === "REVIEW_SUGGESTED") return t("review.suggested");
  if (sub.review === "CONFIRM_PLAN") return t("review.confirmPlan");
  return null;
}

export function price(sub: Subscription): string {
  return formatMoney(sub.price);
}

/** "Spotify Premium renews in 5 days" */
export function renewsPhrase(sub: Subscription, now = new Date()): string {
  return t("renewal.phrase", { name: sub.name, when: formatWhen(daysUntil(sub.nextRenewalAt, now)) });
}

/** "Nov 18 · in 5 days" when it is close, otherwise just "Nov 27". */
export function renewalDateLabel(sub: Subscription, now = new Date()): string {
  const days = daysUntil(sub.nextRenewalAt, now);
  const date = formatDay(sub.nextRenewalAt);
  return days >= 0 && days <= 7 ? `${date} · ${formatWhen(days)}` : date;
}

/** "Monthly · renews Dec 21" */
export function cycleAndRenewal(sub: Subscription): string {
  return t("subs.cycleRenews", { cycle: cycleLabel(sub.cycle), date: formatDay(sub.nextRenewalAt) });
}

function surfaceLabel(surface: UsageSurface): string {
  return t(`surface.${surface.toLowerCase()}`);
}

/** "Phone" · "Phone only · TV not tracked" · "Desktop not connected" */
export function coverageNote(sub: Subscription): string {
  if (!sub.usage) return t("coverage.notConnected", { surface: surfaceLabel("DESKTOP") });
  const tracked = sub.usage.tracked.map(surfaceLabel).join(", ");
  if (sub.usage.untracked.length === 0) return tracked;
  if (sub.usage.untracked.includes("TV")) return t("coverage.onlyNot", { tracked, untracked: surfaceLabel("TV") });
  return t("coverage.only", { tracked });
}

export function recommendationText(sub: Subscription): string {
  const amount = formatMoney(sub.price);
  const count = activeDays(sub) ?? 0;
  switch (recommendationFor(sub)) {
    case "NEEDS_PLAN":
      return t("detail.rec.needsPlan", { name: sub.merchant });
    case "NO_DATA":
      return t("detail.rec.noData", { name: sub.merchant });
    case "GOOD_USE":
      return t("detail.rec.goodUse", { name: sub.merchant, count });
    case "LOW_USE":
      return t("detail.rec.lowUse", { amount, name: sub.merchant, count });
  }
}
