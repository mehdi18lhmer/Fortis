// The Home summary of the subscriptions in the user's Fortis ACCOUNT (backend), as opposed to the
// phone-only list (features/subscriptions/store). Pure logic, tested in accountHome.test.ts.
//
// Money rules (ARCHITECTURE.md §19): amounts come as decimal strings ("59.99", "110.0000") and are
// added in whole minor units, never as floats. Different currencies are never added together: the
// total is in the main currency, and the others are only counted.
import type { ApiSubscription } from "@fortis/contracts";

/** States that no longer cost anything: not in the total, not in the upcoming renewals. */
const ENDED: ReadonlySet<ApiSubscription["state"]> = new Set(["CANCELLED_CONFIRMED", "EXPIRED"]);

/** Still costs money: not cancelled or expired. */
export const isActive = (sub: ApiSubscription) => !ENDED.has(sub.state);

export interface AccountHomeSummary {
  /** Monthly total in the main currency, in minor units; null when nothing could be added. */
  total: { minor: number; currency: string } | null;
  /** Subscriptions in other currencies: shown as a count, never converted or added. */
  otherCurrencyCount: number;
  /** Active subscriptions with no known monthly amount (unknown price or cycle): not in the total. */
  notCountedCount: number;
  /** The next renewals from today on, soonest first (at most `limit`). */
  upcoming: ApiSubscription[];
  activeCount: number;
}

/** "59.99" -> 5999, "110.0000" -> 11000, "0.005" -> 1 (half up). Null if it is not a plain decimal. */
export function toMinor(amount: string): number | null {
  const match = /^(\d{1,12})(?:\.(\d{1,4}))?$/.exec(amount.trim());
  if (!match) return null;
  const fraction = (match[2] ?? "").padEnd(4, "0"); // 4 decimals, as the backend stores
  const tenThousandths = Number(match[1]) * 10_000 + Number(fraction);
  return Math.floor((tenThousandths + 50) / 100);
}

/** 26899 -> "268.99": back to the decimal string the backend and formatDecimal use. Exact, no float. */
export function minorToDecimal(minor: number): string {
  return `${Math.floor(minor / 100)}.${String(minor % 100).padStart(2, "0")}`;
}

/** @param today the user's local date, YYYY-MM-DD */
export function accountHomeSummary(subs: ApiSubscription[], today: string, limit = 3): AccountHomeSummary {
  const active = subs.filter(isActive);

  const byCurrency = new Map<string, { minor: number; count: number }>();
  let notCountedCount = 0;
  for (const sub of active) {
    const minor = sub.monthlyEquivalent ? toMinor(sub.monthlyEquivalent.amount) : null;
    if (minor === null || !sub.monthlyEquivalent) {
      notCountedCount++;
      continue;
    }
    const entry = byCurrency.get(sub.monthlyEquivalent.currency) ?? { minor: 0, count: 0 };
    byCurrency.set(sub.monthlyEquivalent.currency, { minor: entry.minor + minor, count: entry.count + 1 });
  }

  // Main currency: the one most subscriptions use; on a tie, the larger total, then A-Z (stable).
  const ranked = [...byCurrency.entries()].sort(
    ([ca, a], [cb, b]) => b.count - a.count || b.minor - a.minor || ca.localeCompare(cb),
  );
  const main = ranked[0];
  const otherCurrencyCount = ranked.slice(1).reduce((n, [, e]) => n + e.count, 0);

  const upcoming = active
    .filter((s): s is ApiSubscription & { nextRenewal: string } => s.nextRenewal !== null && s.nextRenewal >= today)
    .sort((a, b) => a.nextRenewal.localeCompare(b.nextRenewal) || a.merchant.localeCompare(b.merchant))
    .slice(0, limit);

  return {
    total: main ? { minor: main[1].minor, currency: main[0] } : null,
    otherCurrencyCount,
    notCountedCount,
    upcoming,
    activeCount: active.length,
  };
}

/** Whole days from `today` to `date` (both YYYY-MM-DD local dates): 0 today, 1 tomorrow, -1 yesterday. */
export function daysFrom(today: string, date: string): number {
  const utc = (d: string) => {
    const [y, m, day] = d.split("-").map(Number);
    return Date.UTC(y!, m! - 1, day!);
  };
  return Math.round((utc(date) - utc(today)) / 86_400_000);
}

/** Today in the phone's time zone, YYYY-MM-DD (the backend's renewal dates are local dates). */
export function localToday(now: Date = new Date()): string {
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}`;
}
