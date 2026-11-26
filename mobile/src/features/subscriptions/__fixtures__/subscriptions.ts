// TEST FIXTURES ONLY. Synthetic subscriptions for unit tests; never imported by the app.
// They mirror the design mock-up (drawn on Nov 13), so totals in the tests match the design.

import type { Subscription } from "@fortis/contracts";

function dateIn(days: number, now: Date): string {
  const d = new Date(now.getFullYear(), now.getMonth(), now.getDate() + days);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}

/** 30 days of minutes, with use only on `activeDays` (index → minutes). */
function usage(active: Record<number, number>): number[] {
  return Array.from({ length: 30 }, (_, i) => active[i] ?? 0);
}

function spread(days: number[], minutes: (i: number) => number): Record<number, number> {
  return Object.fromEntries(days.map((d, i) => [d, minutes(i)]));
}

const SPOTIFY_DAYS = [0, 1, 2, 4, 5, 6, 7, 8, 10, 11, 12, 13, 15, 16, 17, 18, 20, 21, 22, 23, 24, 26, 27, 29];
const NETFLIX_DAYS = [1, 4, 8, 11, 15, 18, 22, 26, 29];

export function fixtureSubscriptions(now: Date): Subscription[] {
  const canvaRenewal = dateIn(38, now);
  return [
    {
      id: "canva",
      merchant: "Canva",
      plan: "Pro",
      name: "Canva Pro",
      price: { amount: 11000, currency: "MAD" },
      cycle: "MONTHLY",
      nextRenewalAt: canvaRenewal,
      categories: ["DESIGN"],
      review: "REVIEW_SUGGESTED",
      source: "GMAIL",
      receiptText: `Your Canva Pro subscription has renewed. Your monthly payment is 110 MAD. Your next renewal date is ${canvaRenewal}.`,
      usage: { windowDays: 30, dailyMinutes: usage({ 8: 14, 22: 20 }), tracked: ["PHONE"], untracked: ["DESKTOP", "WEB"] },
    },
    {
      id: "adobe",
      merchant: "Adobe",
      plan: "Photoshop",
      name: "Adobe Photoshop",
      price: { amount: 26000, currency: "MAD" },
      cycle: "MONTHLY",
      nextRenewalAt: dateIn(20, now),
      categories: ["DESIGN"],
      review: "CONFIRM_PLAN",
      source: "FORWARDED_EMAIL",
      receiptText: "Adobe — Thank you for your payment. Creative Cloud: 260,00 MAD charged monthly.",
      usage: null,
    },
    {
      id: "netflix",
      merchant: "Netflix",
      plan: "Standard",
      name: "Netflix",
      price: { amount: 9900, currency: "MAD" },
      cycle: "MONTHLY",
      nextRenewalAt: dateIn(14, now),
      categories: ["STREAMING", "VIDEO"],
      review: "NONE",
      source: "FORWARDED_EMAIL",
      receiptText: "Your Netflix Standard membership has been renewed. Amount: 99 MAD per month.",
      usage: { windowDays: 30, dailyMinutes: usage(spread(NETFLIX_DAYS, (i) => 45 + ((i * 17) % 50))), tracked: ["PHONE"], untracked: ["TV"] },
    },
    {
      id: "spotify",
      merchant: "Spotify",
      plan: "Premium",
      name: "Spotify Premium",
      price: { amount: 6500, currency: "MAD" },
      cycle: "MONTHLY",
      nextRenewalAt: dateIn(5, now),
      categories: ["STREAMING", "MUSIC"],
      review: "NONE",
      source: "GMAIL",
      receiptText: "Spotify Premium Individual — 65 MAD / month. Thanks for listening.",
      usage: { windowDays: 30, dailyMinutes: usage(spread(SPOTIFY_DAYS, (i) => 25 + ((i * 13) % 40))), tracked: ["PHONE"], untracked: [] },
    },
  ];
}
