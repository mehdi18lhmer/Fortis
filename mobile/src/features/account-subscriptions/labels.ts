// Labels for a subscription from the Fortis API (§18 step 10: "merchant, amount, cycle, renewal, evidence,
// source/coverage, safe action" — correctly labeled).
//
// "Correctly labeled" means honest: unknown is said as unknown (never 0), a renewal date says where it
// came from, a receipt-backed subscription is a claim ("from a receipt you confirmed"), and the app never
// shows a value level the team has not approved.
//
// Pure functions. The translator and the date formatter are passed in, so these run in Node tests
// (labels.test.ts) without React Native.
import type { ApiBillingCycle, ApiEvidence, ApiSubscription, ApiValueAssessment } from "@fortis/contracts";

export type Translate = (key: string, params?: Record<string, string | number>) => string;
export type FormatDay = (isoDate: string) => string;

/**
 * A calendar date ("2026-12-05") as a LOCAL date. `new Date("2026-12-05")` would mean midnight UTC, which
 * west of UTC is still 4 December. Full instants ("2026-12-02T09:00:00Z") are parsed normally.
 */
export function toLocalDate(iso: string): Date {
  const day = /^(\d{4})-(\d{2})-(\d{2})$/.exec(iso);
  return day ? new Date(Number(day[1]), Number(day[2]) - 1, Number(day[3])) : new Date(iso);
}

/** "59.99" -> "59.99 MAD" in the user's locale. Display only: no arithmetic on money here. */
export function formatDecimal(amount: string, currency: string, locale: string): string {
  const value = Number(amount);
  if (!Number.isFinite(value)) return `${amount} ${currency}`;
  const decimals = Math.max(2, (amount.split(".")[1] ?? "").length);
  try {
    return `${new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: decimals }).format(value)} ${currency}`;
  } catch {
    return `${amount} ${currency}`;
  }
}

const CYCLES: ApiBillingCycle[] = ["WEEKLY", "MONTHLY", "QUARTERLY", "SEMIANNUAL", "ANNUAL", "BIENNIAL", "IRREGULAR"];

/** "59.99 MAD · monthly", "Price unknown", or "… · billing period unknown". */
export function priceText(sub: ApiSubscription, t: Translate, locale: string): string {
  const { amount, currency, billingCycle } = sub.price;
  if (amount === null || currency === null) return t("account.priceUnknown");
  const money = formatDecimal(amount, currency, locale);
  return billingCycle && CYCLES.includes(billingCycle)
    ? t("account.priceWithCycle", { amount: money, cycle: t(`account.cycle.${billingCycle}`) })
    : t("account.priceNoCycle", { amount: money });
}

/** "≈ 100.00 MAD per month" for a non-monthly plan; null when it adds nothing or is unknown. */
export function monthlyText(sub: ApiSubscription, t: Translate, locale: string): string | null {
  if (!sub.monthlyEquivalent || sub.price.billingCycle === "MONTHLY") return null;
  return t("account.monthly", { amount: formatDecimal(sub.monthlyEquivalent.amount, sub.monthlyEquivalent.currency, locale) });
}

/** The renewal date AND where it came from — a date is only as good as its source. */
export function renewalText(sub: ApiSubscription, t: Translate, day: FormatDay): string {
  if (!sub.nextRenewal) return t("account.renewalUnknown");
  const source =
    sub.nextRenewalBasis === "STATED_ON_EVIDENCE" ? "receipt"
      : sub.nextRenewalBasis === "USER_PROVIDED" ? "user"
        : sub.nextRenewalBasis === "ESTIMATED" ? "estimated"
          : "unrecorded";
  return t("account.renewal", { date: day(sub.nextRenewal), source: t(`account.basis.${source}`) });
}

export function reminderText(sub: ApiSubscription, t: Translate, day: FormatDay): string | null {
  return sub.nextReminder ? t("account.reminder", { date: day(sub.nextReminder.dueAt) }) : null;
}

const STATES = ["LIKELY", "CONFIRMED_BILLING", "TRIAL", "PAYMENT_FAILED", "PAUSED", "CANCELLATION_REQUESTED"] as const;

/** LIKELY = "From a receipt you confirmed": a billing claim, not proof of payment (§6, §19.7). */
export function stateText(sub: ApiSubscription, t: Translate): string {
  return t(`account.state.${(STATES as readonly string[]).includes(sub.state) ? sub.state : "OTHER"}`);
}

/** No device connected is NOT "no usage" (§19.6). */
export function coverageText(sub: ApiSubscription, t: Translate): string {
  return t(sub.usageCoverage === "NONE_CONNECTED" ? "account.coverage.NONE_CONNECTED" : "account.coverage.UNKNOWN");
}

export function evidenceText(sub: ApiSubscription, t: Translate): string {
  return t("account.evidenceCount", { count: sub.evidenceCount });
}

export type SafeAction = "ADD_PRICE" | "ADD_RENEWAL_DATE" | "CONFIRM_RENEWAL_DATE" | "REMINDER_SET" | "NOTHING_TO_DO";

/**
 * The one safe next step to suggest (§18 step 10 "safe action"). Informational only: it never pays,
 * cancels or changes anything (§19.10). The most useful missing fact comes first.
 */
export function safeAction(sub: ApiSubscription): SafeAction {
  if (sub.price.amount === null) return "ADD_PRICE";
  if (!sub.nextRenewal) return "ADD_RENEWAL_DATE";
  if (sub.nextRenewalBasis === null) return "CONFIRM_RENEWAL_DATE";
  if (sub.nextReminder) return "REMINDER_SET";
  return "NOTHING_TO_DO";
}

/** The value check, or why it is not shown. A withheld (unapproved) level is never shown (§9.4). */
export function valueText(assessment: ApiValueAssessment, t: Translate): string {
  if (assessment.withheldReason === "POLICY_NOT_APPROVED") return t("account.value.pending");
  if (assessment.withheldReason === "NOT_ASSESSED_YET" || assessment.level === null) return t("account.value.notYet");
  const level = t(`account.value.level.${assessment.level}`);
  return assessment.provisional ? `${level} · ${t("account.value.provisional")}` : level;
}

const QUOTE_ORDER = ["merchant", "plan", "amount", "currency", "billingCycle", "renewalDate"] as const;

/** The supporting quotes of one evidence row, in a stable field order, with translated field names. */
export function quoteRows(evidence: ApiEvidence, t: Translate): { field: string; quote: string }[] {
  return QUOTE_ORDER.filter((f) => evidence.supportingQuotes[f]).map((f) => ({
    field: t(`account.quoteField.${f}`),
    quote: evidence.supportingQuotes[f] as string,
  }));
}

export function evidenceSourceText(evidence: ApiEvidence, t: Translate): string {
  const known = ["PASTED_TEXT", "EMAIL_RECEIPT", "DOCUMENT_UPLOAD"];
  return t(`account.evidenceSource.${known.includes(evidence.sourceType) ? evidence.sourceType : "OTHER"}`);
}
