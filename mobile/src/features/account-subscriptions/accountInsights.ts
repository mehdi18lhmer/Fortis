// The Insights numbers for the subscriptions in the user's Fortis ACCOUNT (backend). Pure logic,
// tested in accountInsights.test.ts. Same money rules as accountHome.ts: exact minor units, one
// currency (the main one), other currencies only counted, never converted.
import type { ApiSubscription } from "@fortis/contracts";
import { accountHomeSummary, daysFrom, isActive, minorToDecimal, toMinor } from "./accountHome";

export interface SpendSlice {
  id: string;
  label: string;
  /** Monthly amount in the main currency, decimal string ("59.99"). */
  amount: string;
  /** Whole percent of the main-currency total; the slices add up to exactly 100. */
  share: number;
}

export interface AccountInsights {
  /** Monthly total in the main currency, decimal string, or null when nothing could be added. */
  monthly: { amount: string; currency: string } | null;
  /** The same total over 12 months, decimal string. */
  yearly: string | null;
  slices: SpendSlice[];
  otherCurrencyCount: number;
  notCountedCount: number;
  activeCount: number;
  /** Days until the next renewal from today on, or null when no renewal date is known. */
  nextRenewalDays: number | null;
}

/**
 * Largest-remainder rounding: whole percents that always add up to 100, so the legend never shows
 * 99% or 101%. Ties go to the earlier slice.
 */
export function percentShares(minors: number[]): number[] {
  const total = minors.reduce((a, b) => a + b, 0);
  if (total <= 0) return minors.map(() => 0);
  const exact = minors.map((m) => (m * 100) / total);
  const shares = exact.map(Math.floor);
  let left = 100 - shares.reduce((a, b) => a + b, 0);
  const order = exact.map((e, i) => ({ i, rest: e - Math.floor(e) })).sort((a, b) => b.rest - a.rest || a.i - b.i);
  for (const { i } of order) {
    if (left <= 0) break;
    shares[i]! += 1;
    left--;
  }
  return shares;
}

/** @param today the user's local date, YYYY-MM-DD */
export function accountInsights(subs: ApiSubscription[], today: string): AccountInsights {
  const summary = accountHomeSummary(subs, today, 1);
  const main = summary.total;

  const parts = main
    ? subs
        .filter((s) => isActive(s) && s.monthlyEquivalent?.currency === main.currency)
        .map((s) => ({ sub: s, minor: toMinor(s.monthlyEquivalent!.amount) }))
        .filter((p): p is { sub: ApiSubscription; minor: number } => p.minor !== null)
        .sort((a, b) => b.minor - a.minor || a.sub.merchant.localeCompare(b.sub.merchant))
    : [];
  const shares = percentShares(parts.map((p) => p.minor));

  const next = summary.upcoming[0];
  return {
    monthly: main ? { amount: minorToDecimal(main.minor), currency: main.currency } : null,
    yearly: main ? minorToDecimal(main.minor * 12) : null,
    slices: parts.map((p, i) => ({ id: p.sub.id, label: p.sub.merchant, amount: minorToDecimal(p.minor), share: shares[i]! })),
    otherCurrencyCount: summary.otherCurrencyCount,
    notCountedCount: summary.notCountedCount,
    activeCount: summary.activeCount,
    nextRenewalDays: next?.nextRenewal ? daysFrom(today, next.nextRenewal) : null,
  };
}
