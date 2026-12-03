// Receipt extraction — pure, no React / no I/O, so it is unit-testable.
//
// Stand-in for the API's AI receipt extraction (ai/ layer). It returns the same
// draft shape. Nothing is saved until the customer confirms it (ARCHITECTURE.md §0 rule 6, §3.1).

import type { BillingCycle, Currency, Money } from "@fortis/contracts";

export interface ReceiptDraft {
  merchant?: string;
  plan?: string;
  price?: Money;
  cycle?: BillingCycle;
  /** ISO date (YYYY-MM-DD). */
  nextRenewalAt?: string;
}

export const RECEIPT_FIELDS = ["merchant", "plan", "price", "cycle", "nextRenewalAt"] as const;
export type ReceiptField = (typeof RECEIPT_FIELDS)[number];

const KNOWN_MERCHANTS = [
  "Canva", "Netflix", "Spotify", "Adobe", "YouTube", "Apple", "iCloud", "Google", "Microsoft",
  "Amazon Prime", "Disney+", "Deezer", "Shahid", "OSN", "Anghami", "ChatGPT", "OpenAI", "Notion",
  "Dropbox", "Figma", "Duolingo", "LinkedIn", "PlayStation", "Xbox",
];

const PLAN_WORDS = "Pro|Premium|Plus|Standard|Basic|Essential|Family|Duo|Individual|Student|Business|Teams?|Ultimate|One";

const MONTHS: Record<string, number> = {
  january: 0, jan: 0, janvier: 0, janv: 0,
  february: 1, feb: 1, fevrier: 1, février: 1, fevr: 1, févr: 1,
  march: 2, mar: 2, mars: 2,
  april: 3, apr: 3, avril: 3, avr: 3,
  may: 4, mai: 4,
  june: 5, jun: 5, juin: 5,
  july: 6, jul: 6, juillet: 6, juil: 6,
  august: 7, aug: 7, aout: 7, août: 7,
  september: 8, sep: 8, sept: 8, septembre: 8,
  october: 9, oct: 9, octobre: 9,
  november: 10, nov: 10, novembre: 10,
  december: 11, dec: 11, décembre: 11, decembre: 11, déc: 11,
};

const CURRENCY_ALIASES: Record<string, Currency> = {
  mad: "MAD", dh: "MAD", dhs: "MAD", dirham: "MAD", dirhams: "MAD",
  eur: "EUR", "€": "EUR", euro: "EUR", euros: "EUR",
  usd: "USD", $: "USD",
};

function escapeRegExp(text: string): string {
  return text.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function findMerchant(text: string): string | undefined {
  const known = KNOWN_MERCHANTS.find((name) => new RegExp(`(^|[^\\w])${escapeRegExp(name)}([^\\w]|$)`, "i").test(text));
  if (known) return known;
  // "Your Acme subscription" / "Votre abonnement Acme"
  const generic =
    // Only the lead-in word is case-insensitive; the merchant itself must be capitalised.
    text.match(/\b[Yy]our\s+([A-Z][\w+&.-]*(?:\s[A-Z][\w+&.-]*)?)\s+(?:subscription|membership|plan)/) ??
    text.match(/\b[Aa]bonnement\s+([A-Z][\w+&.-]*)/);
  return generic?.[1];
}

function findPlan(text: string, merchant: string | undefined): string | undefined {
  if (merchant) {
    const afterMerchant = text.match(new RegExp(`${escapeRegExp(merchant)}\\s+(${PLAN_WORDS})\\b`, "i"));
    if (afterMerchant?.[1]) return capitalize(afterMerchant[1]);
  }
  const anywhere = text.match(new RegExp(`\\b(${PLAN_WORDS})\\s+(?:plan|subscription|membership|offer|formule)`, "i"));
  return anywhere?.[1] ? capitalize(anywhere[1]) : undefined;
}

function capitalize(word: string): string {
  return word.charAt(0).toUpperCase() + word.slice(1).toLowerCase();
}

function parseNumber(raw: string): number | undefined {
  // "1 320,50" · "1,320.50" · "110" · "99.00"
  const compact = raw.replace(/\s/g, "");
  const lastSep = Math.max(compact.lastIndexOf(","), compact.lastIndexOf("."));
  let normalized = compact;
  if (lastSep !== -1 && compact.length - lastSep - 1 <= 2) {
    normalized = compact.slice(0, lastSep).replace(/[.,]/g, "") + "." + compact.slice(lastSep + 1);
  } else {
    normalized = compact.replace(/[.,]/g, "");
  }
  const value = Number(normalized);
  return Number.isFinite(value) && value > 0 ? value : undefined;
}

function findPrice(text: string): Money | undefined {
  const number = "(\\d{1,3}(?:[ ,.]\\d{3})*(?:[.,]\\d{1,2})?|\\d+(?:[.,]\\d{1,2})?)";
  const currency = "(MAD|DHS?|dirhams?|EUR|euros?|€|USD|\\$)";
  const after = text.match(new RegExp(`${number}\\s?${currency}`, "i"));
  const before = text.match(new RegExp(`${currency}\\s?${number}`, "i"));
  const [rawNumber, rawCurrency] = after ? [after[1], after[2]] : before ? [before[2], before[1]] : [undefined, undefined];
  if (!rawNumber || !rawCurrency) return undefined;
  const value = parseNumber(rawNumber);
  const code = CURRENCY_ALIASES[rawCurrency.toLowerCase()];
  return value && code ? { amount: Math.round(value * 100), currency: code } : undefined;
}

function findCycle(text: string): BillingCycle | undefined {
  if (/\b(year|yearly|annual|annually|annuel(?:le)?|par an|\/\s?yr)\b/i.test(text)) return "YEARLY";
  if (/\b(month|monthly|mensuel(?:le)?|par mois|\/\s?mo)\b/i.test(text)) return "MONTHLY";
  return undefined;
}

function iso(year: number, month: number, day: number): string | undefined {
  const date = new Date(Date.UTC(year, month, day));
  if (date.getUTCMonth() !== month || date.getUTCDate() !== day) return undefined;
  return date.toISOString().slice(0, 10);
}

function findRenewal(text: string): string | undefined {
  // Prefer the date that follows a "next renewal / billing" phrase, then any date.
  const anchor = text.search(/(next|renew|renouvel|prochain|billing date|échéance)/i);
  const scope = anchor >= 0 ? text.slice(anchor) : text;
  for (const candidate of [scope, text]) {
    const isoMatch = candidate.match(/(\d{4})-(\d{2})-(\d{2})/);
    if (isoMatch) return iso(Number(isoMatch[1]), Number(isoMatch[2]) - 1, Number(isoMatch[3]));

    const monthFirst = candidate.match(/([A-Za-zÀ-ÿ]{3,9})\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+(\d{4})/);
    if (monthFirst) {
      const month = MONTHS[monthFirst[1]!.toLowerCase()];
      if (month !== undefined) return iso(Number(monthFirst[3]), month, Number(monthFirst[2]));
    }
    const dayFirst = candidate.match(/(\d{1,2})(?:er)?\s+([A-Za-zÀ-ÿ]{3,9})\.?\s+(\d{4})/);
    if (dayFirst) {
      const month = MONTHS[dayFirst[2]!.toLowerCase()];
      if (month !== undefined) return iso(Number(dayFirst[3]), month, Number(dayFirst[1]));
    }
    const numeric = candidate.match(/(\d{1,2})\/(\d{1,2})\/(\d{4})/);
    if (numeric) return iso(Number(numeric[3]), Number(numeric[2]) - 1, Number(numeric[1]));
  }
  return undefined;
}

export function parseReceipt(text: string): ReceiptDraft {
  const clean = text.replace(/\s+/g, " ").trim();
  if (!clean) return {};
  const merchant = findMerchant(clean);
  return {
    merchant,
    plan: findPlan(clean, merchant),
    price: findPrice(clean),
    cycle: findCycle(clean),
    nextRenewalAt: findRenewal(clean),
  };
}

/** A draft can be saved once it has the fields a subscription needs. */
export function isComplete(draft: ReceiptDraft): draft is Required<Pick<ReceiptDraft, "merchant" | "price" | "cycle" | "nextRenewalAt">> & ReceiptDraft {
  return Boolean(draft.merchant && draft.price && draft.cycle && draft.nextRenewalAt);
}
