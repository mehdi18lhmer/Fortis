// Derived values for the subscription screens. Pure functions — no React, no i18n.

import type { Subscription, SubscriptionCategory } from "@fortis/contracts";

const DAY_MS = 24 * 60 * 60 * 1000;

export function monthlyCost(sub: Subscription): number {
  return sub.cycle === "YEARLY" ? Math.round(sub.price.amount / 12) : sub.price.amount;
}

/** The currency totals are shown in. Amounts in other currencies are never added in (ARCHITECTURE.md §6 schema rules). */
export const HOME_CURRENCY = "MAD";

/** Estimated monthly-equivalent spend, counting only subscriptions billed in `currency`. */
export function totalMonthly(subs: Subscription[], currency = HOME_CURRENCY): number {
  return subs.reduce((sum, sub) => (sub.price.currency === currency ? sum + monthlyCost(sub) : sum), 0);
}

/** How many subscriptions are billed in another currency, and so left out of the total. */
export function otherCurrencyCount(subs: Subscription[], currency = HOME_CURRENCY): number {
  return subs.filter((sub) => sub.price.currency !== currency).length;
}

export function dayDiff(iso: string, now: Date): number {
  const target = new Date(iso);
  const a = new Date(target.getFullYear(), target.getMonth(), target.getDate()).getTime();
  const b = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  return Math.round((a - b) / DAY_MS);
}

export function byNextRenewal(subs: Subscription[]): Subscription[] {
  return [...subs].sort((a, b) => a.nextRenewalAt.localeCompare(b.nextRenewalAt));
}

export function byPrice(subs: Subscription[]): Subscription[] {
  return [...subs].sort((a, b) => monthlyCost(b) - monthlyCost(a));
}

export const RENEWING_SOON_DAYS = 7;

export function isRenewingSoon(sub: Subscription, now: Date): boolean {
  const days = dayDiff(sub.nextRenewalAt, now);
  return days >= 0 && days <= RENEWING_SOON_DAYS;
}

export function needsReview(sub: Subscription): boolean {
  return sub.review !== "NONE";
}

export function activeDays(sub: Subscription): number | null {
  return sub.usage ? sub.usage.dailyMinutes.filter((m) => m > 0).length : null;
}

/** Share of days used, 0..1, or null without usage data. */
export function usageRatio(sub: Subscription): number | null {
  const days = activeDays(sub);
  return days === null || !sub.usage ? null : days / sub.usage.windowDays;
}

/** Below this share of active days, Fortis suggests a review. */
export const LOW_USAGE_RATIO = 0.5;

export type Recommendation = "LOW_USE" | "GOOD_USE" | "NEEDS_PLAN" | "NO_DATA";

export function recommendationFor(sub: Subscription): Recommendation {
  if (sub.review === "CONFIRM_PLAN") return "NEEDS_PLAN";
  const ratio = usageRatio(sub);
  if (ratio === null) return "NO_DATA";
  return ratio < LOW_USAGE_RATIO ? "LOW_USE" : "GOOD_USE";
}

/** The subscription Fortis most wants the customer to look at (lowest use first). */
export function topReview(subs: Subscription[]): Subscription | undefined {
  return subs
    .filter((s) => s.review === "REVIEW_SUGGESTED")
    .sort((a, b) => (usageRatio(a) ?? 1) - (usageRatio(b) ?? 1) || monthlyCost(b) - monthlyCost(a))[0];
}

export interface SpendSlice {
  id: string;
  label: string;
  amount: number;
  share: number;
}

/** Monthly spend split by merchant, largest first. Shares are rounded to sum to 100. */
export function spendSplit(all: Subscription[], currency = HOME_CURRENCY): SpendSlice[] {
  const subs = all.filter((s) => s.price.currency === currency);
  const total = totalMonthly(subs, currency);
  if (total === 0) return [];
  const slices = byPrice(subs).map((s) => ({ id: s.id, label: s.merchant, amount: monthlyCost(s), raw: (monthlyCost(s) / total) * 100 }));
  const floored = slices.map((s) => Math.floor(s.raw));
  let remainder = 100 - floored.reduce((a, b) => a + b, 0);
  const order = slices.map((s, i) => ({ i, frac: s.raw - Math.floor(s.raw) })).sort((a, b) => b.frac - a.frac);
  for (const { i } of order) {
    if (remainder <= 0) break;
    floored[i] = (floored[i] ?? 0) + 1;
    remainder -= 1;
  }
  return slices.map((s, i) => ({ id: s.id, label: s.label, amount: s.amount, share: floored[i] ?? 0 }));
}

export function categoriesOf(sub: Subscription): SubscriptionCategory[] {
  return sub.categories.length ? sub.categories : ["OTHER"];
}

export function matchesQuery(sub: Subscription, query: string): boolean {
  const q = query.trim().toLowerCase();
  if (!q) return true;
  return [sub.name, sub.merchant, sub.plan].some((field) => field.toLowerCase().includes(q));
}

export function slug(text: string): string {
  return text.toLowerCase().normalize("NFKD").replace(/[^\w]+/g, "-").replace(/^-|-$/g, "") || "subscription";
}
