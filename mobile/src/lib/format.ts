// Locale-aware formatting for money and dates. All money is in minor units (centimes).
import type { BillingCycle, Money } from "@fortis/contracts";
import { getLocale, t } from "../i18n";

const DAY_MS = 24 * 60 * 60 * 1000;

/** Formatters follow the current language; each locale's formatter is built once and cached. */
function numberFormat(options: Intl.NumberFormatOptions): (value: number) => string {
  const cache = new Map<string, Intl.NumberFormat | null>();
  return (value) => {
    const locale = getLocale();
    if (!cache.has(locale)) {
      try {
        cache.set(locale, new Intl.NumberFormat(locale, options));
      } catch {
        cache.set(locale, null);
      }
    }
    return cache.get(locale)?.format(value) ?? value.toFixed(options.maximumFractionDigits ?? 0);
  };
}

const wholeNumber = numberFormat({ maximumFractionDigits: 0 });
const twoDecimals = numberFormat({ minimumFractionDigits: 2, maximumFractionDigits: 2 });

/** "1,320" — whole units, no currency. */
export function formatAmount(minor: number): string {
  return wholeNumber(Math.round(minor / 100));
}

/** "110 MAD". Cents are shown only when the amount is not whole. */
export function formatMoney(money: Money): string {
  const units = money.amount / 100;
  const text = Number.isInteger(units) ? wholeNumber(units) : twoDecimals(units);
  return `${text} ${money.currency}`;
}

/** Splits 534.00 into ["534", ".00"] for the large Home figure. */
export function splitAmount(minor: number): { whole: string; cents: string } {
  const fixed = twoDecimals(minor / 100);
  const match = fixed.match(/^(.*?)([.,]\d{2})$/);
  return match ? { whole: match[1] ?? fixed, cents: match[2] ?? "" } : { whole: fixed, cents: "" };
}

/** Monthly cost of a subscription, in minor units. */
export function monthlyMinor(price: Money, cycle: BillingCycle): number {
  return cycle === "YEARLY" ? Math.round(price.amount / 12) : price.amount;
}

function dateFormat(options: Intl.DateTimeFormatOptions): (date: Date) => string {
  const cache = new Map<string, Intl.DateTimeFormat | null>();
  return (date) => {
    const locale = getLocale();
    if (!cache.has(locale)) {
      try {
        cache.set(locale, new Intl.DateTimeFormat(locale, options));
      } catch {
        cache.set(locale, null);
      }
    }
    return cache.get(locale)?.format(date) ?? date.toDateString();
  };
}

const dayMonth = dateFormat({ month: "short", day: "numeric" });
const fullDate = dateFormat({ month: "short", day: "numeric", year: "numeric" });
const monthShort = dateFormat({ month: "short" });
const monthYear = dateFormat({ month: "short", year: "numeric" });

/** "Nov 18" */
export const formatDay = (iso: string | Date) => dayMonth(new Date(iso));
/** "Dec 21, 2026" */
export const formatFullDate = (iso: string | Date) => fullDate(new Date(iso));
/** "Jun" */
export const formatMonth = (date: Date) => monthShort(date);
/** "Nov 2026" */
export const formatMonthYear = (date: Date) => monthYear(date);

function startOfDay(date: Date): number {
  return new Date(date.getFullYear(), date.getMonth(), date.getDate()).getTime();
}

/** Whole calendar days from today until `iso` (0 = today, negative = past). */
export function daysUntil(iso: string, now: Date = new Date()): number {
  return Math.round((startOfDay(new Date(iso)) - startOfDay(now)) / DAY_MS);
}

export function addDays(date: Date, days: number): Date {
  const next = new Date(date);
  next.setDate(next.getDate() + days);
  return next;
}

/** "today" · "tomorrow" · "in 5 days" */
export function formatWhen(days: number): string {
  if (days <= 0) return t("time.today");
  if (days === 1) return t("time.tomorrow");
  return t("time.inDays", { count: days });
}

/** "Today" · "Yesterday" · "Nov 10" — for alert timestamps. */
export function formatAgo(iso: string, now: Date = new Date()): string {
  const days = -daysUntil(iso, now);
  if (days <= 0) return t("time.todayCap");
  if (days === 1) return t("time.yesterday");
  return formatDay(iso);
}

export function cycleLabel(cycle: BillingCycle): string {
  return cycle === "YEARLY" ? t("cycle.yearly") : t("cycle.monthly");
}
