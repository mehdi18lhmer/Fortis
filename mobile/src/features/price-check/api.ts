// Official price check of a subscription (ARCHITECTURE.md §3.2, ADR 0007). The server's Research Agent
// searches the web; only prices Fortis read itself on the provider's own site come back as official.
import { apiGet, apiSend, type ApiSession } from "../../api/client";
import { formatDecimal, type Translate } from "../account-subscriptions/labels";

export type PriceCheckStatus = "NOT_CHECKED" | "CHECKING" | "DONE" | "NOT_SUPPORTED" | "FAILED" | "EXPIRED";
export type ComparisonResult = "SAME" | "YOU_PAY_MORE" | "YOU_PAY_LESS" | "NOT_COMPARABLE" | "NO_MATCHING_PLAN" | "YOUR_PRICE_UNKNOWN";

export interface ApiOfficialPrice {
  plan: string;
  amount: string;
  currency: string;
  billingCycle: string;
  taxTreatment: string;
  sourceUrl: string;
  sourceDomain: string;
  retrievedAt: string;
  matchesYourPlan: boolean;
}

export interface ApiPriceCheck {
  status: PriceCheckStatus;
  provider: string;
  country: string;
  checkedAt: string | null;
  expiresAt: string | null;
  officialPrices: ApiOfficialPrice[];
  unverifiedFindings: number;
  comparison: {
    result: ComparisonResult;
    yourPlan: string | null;
    yourAmount: string | null;
    yourCurrency: string | null;
    yourBillingCycle: string | null;
    officialPlan: string | null;
    officialAmount: string | null;
    difference: string | null;
  } | null;
  domainsVersion: string | null;
  /** The last official price change of the user's plan seen by the price watch (90 days), or null. */
  latestChange?: ApiOfficialChange | null;
  /** The billing country's VAT rate, read on its tax authority's own site (ADR 0017), or null. Context only. */
  countryVat?: ApiCountryVat | null;
}

export interface ApiCountryVat {
  country: string;
  ratePercent: string;
  rateKind: "STANDARD" | "DIGITAL_SERVICES";
  appliesTo: string | null;
  sourceUrl: string;
  sourceDomain: string;
  checkedAt: string;
  domainsVersion: string | null;
}

export interface ApiOfficialChange {
  plan: string;
  currency: string;
  billingCycle: string;
  oldAmount: string;
  newAmount: string;
  sourceUrl: string;
  previousCheckedAt: string;
  checkedAt: string;
}

export const fetchPriceCheck = (session: ApiSession | null, subscriptionId: string, signal?: AbortSignal) =>
  apiGet<ApiPriceCheck>(session, `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/price-check`, { signal });

export const requestPriceCheck = (session: ApiSession | null, subscriptionId: string) =>
  apiSend<ApiPriceCheck>(session, "POST", `/v1/subscriptions/${encodeURIComponent(subscriptionId)}/price-check`);

/** A check can be started (again) from these states. */
export const canStart = (status: PriceCheckStatus) => status === "NOT_CHECKED" || status === "EXPIRED" || status === "FAILED";

const CYCLES = ["WEEKLY", "MONTHLY", "QUARTERLY", "SEMIANNUAL", "ANNUAL", "BIENNIAL", "IRREGULAR"];

/** "45.00 MAD · monthly" */
export function officialPriceText(p: ApiOfficialPrice, t: Translate, locale: string): string {
  const money = formatDecimal(p.amount, p.currency, locale);
  return CYCLES.includes(p.billingCycle)
    ? t("account.priceWithCycle", { amount: money, cycle: t(`account.cycle.${p.billingCycle}`) })
    : money;
}

/** The status line under the title. */
export function statusText(check: ApiPriceCheck, t: Translate): string {
  switch (check.status) {
    case "NOT_CHECKED": return t("priceCheck.notChecked");
    case "CHECKING": return t("priceCheck.checking");
    case "NOT_SUPPORTED": return t("priceCheck.notSupported", { provider: check.provider });
    case "FAILED": return t("priceCheck.failed");
    case "EXPIRED": return t("priceCheck.expired");
    case "DONE": return check.officialPrices.length > 0 ? t("priceCheck.found") : t("priceCheck.noneVerified");
  }
}

/** What the comparison says, in words. Never a tax explanation (ARCHITECTURE.md §14). */
export function comparisonText(check: ApiPriceCheck, t: Translate, locale: string): string | null {
  const c = check.comparison;
  if (!c) return null;
  const money = (amount: string | null, currency: string | null) =>
    amount && currency ? formatDecimal(amount, currency, locale) : "";
  switch (c.result) {
    case "SAME": return t("priceCheck.same", { plan: c.officialPlan ?? "" });
    case "YOU_PAY_MORE":
      return t("priceCheck.more", { difference: money(c.difference, c.yourCurrency), plan: c.officialPlan ?? "" });
    case "YOU_PAY_LESS":
      return t("priceCheck.less", { difference: money(c.difference, c.yourCurrency), plan: c.officialPlan ?? "" });
    case "NOT_COMPARABLE": return t("priceCheck.notComparable", { plan: c.officialPlan ?? "" });
    case "NO_MATCHING_PLAN": return t("priceCheck.noMatchingPlan");
    case "YOUR_PRICE_UNKNOWN": return t("priceCheck.yourPriceUnknown");
  }
}

/**
 * "The official price of Premium went up: 45.00 MAD → 49.00 MAD …". It is the provider's listed price, read on its own
 * site at two checks; whether the user's bill changes only their next bill shows (ARCHITECTURE.md §19.7).
 */
export function changeText(check: ApiPriceCheck, t: Translate, locale: string, day: (iso: string) => string): string | null {
  const c = check.latestChange;
  if (!c) return null;
  const up = Number(c.newAmount) > Number(c.oldAmount);
  return t(up ? "priceCheck.changedUp" : "priceCheck.changedDown", {
    plan: c.plan,
    before: formatDecimal(c.oldAmount, c.currency, locale),
    after: formatDecimal(c.newAmount, c.currency, locale),
    date: day(c.checkedAt),
    previous: day(c.previousCheckedAt),
  });
}

/** "Morocco" for "MA" where the platform knows region names; the code itself otherwise. */
export function countryName(code: string, locale: string): string {
  try {
    return new Intl.DisplayNames([locale], { type: "region", fallback: "code" }).of(code) ?? code;
  } catch {
    return code;
  }
}

/**
 * "VAT (Morocco): 20% (standard rate), from www.tax.gov.ma, checked …". Only a rate Fortis read itself on the tax
 * authority's site; it is context, never an explanation of the user's price (ARCHITECTURE.md §14, ADR 0017).
 */
export function vatText(check: ApiPriceCheck, t: Translate, locale: string, day: (iso: string) => string): string | null {
  const v = check.countryVat;
  if (!v) return null;
  const rate = locale.startsWith("fr") ? v.ratePercent.replace(".", ",") : v.ratePercent;
  return t(v.rateKind === "DIGITAL_SERVICES" ? "priceCheck.vatDigital" : "priceCheck.vatStandard", {
    country: countryName(v.country, locale),
    rate,
    site: v.sourceDomain,
    date: day(v.checkedAt),
  });
}
