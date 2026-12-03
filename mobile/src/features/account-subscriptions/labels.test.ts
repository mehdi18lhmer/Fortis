import type { ApiEvidence, ApiSubscription, ApiValueAssessment } from "@fortis/contracts";
import { resources } from "@fortis/i18n";
import { describe, expect, it } from "vitest";
import {
  coverageText, evidenceSourceText, formatDecimal, monthlyText, priceText, quoteRows, reminderText, renewalText,
  safeAction, stateText, toLocalDate, valueText, type Translate,
} from "./labels";

// A real translator over the shared JSON (English), so a missing key shows up as the key itself.
function translator(lang: keyof typeof resources): Translate {
  return (key, params) => {
    const value = key.split(".").reduce<unknown>((node, part) => (node as Record<string, unknown> | undefined)?.[part], resources[lang]);
    if (typeof value !== "string") return `MISSING:${key}`;
    return value.replace(/\{\{(\w+)\}\}/g, (_, name: string) => String(params?.[name] ?? ""));
  };
}
const t = translator("en");
const day = (iso: string) => `DAY(${iso})`;

const SPOTIFY: ApiSubscription = {
  id: "sub-1",
  merchant: "Spotify",
  plan: "Premium",
  price: { amount: "59.99", currency: "MAD", billingCycle: "MONTHLY" },
  monthlyEquivalent: { amount: "59.99", currency: "MAD" },
  nextRenewal: "2026-12-05",
  nextRenewalBasis: "STATED_ON_EVIDENCE",
  state: "LIKELY",
  evidenceCount: 1,
  lastVerifiedAt: "2026-12-02T01:58:53Z",
  nextReminder: { targetDate: "2026-12-05", leadDays: 7, dueAt: "2026-12-02T09:00:00Z", state: "QUEUED" },
  usageCoverage: "NONE_CONNECTED",
};

const with_ = (patch: Partial<ApiSubscription>): ApiSubscription => ({ ...SPOTIFY, ...patch });

describe("the card says what we know, and says unknown as unknown", () => {
  it("price with its cycle", () => {
    expect(priceText(SPOTIFY, t, "en-US")).toBe("59.99 MAD · monthly");
  });

  it("an unknown price is 'Price unknown', never 0", () => {
    const text = priceText(with_({ price: { amount: null, currency: null, billingCycle: null } }), t, "en-US");
    expect(text).toBe("Price unknown");
    expect(text).not.toMatch(/0/);
  });

  it("an unknown cycle is said", () => {
    expect(priceText(with_({ price: { amount: "10", currency: "EUR", billingCycle: "UNKNOWN" } }), t, "en-US"))
      .toBe("10.00 EUR · billing period unknown");
  });

  it("a yearly plan also shows its monthly equivalent; a monthly one does not repeat it", () => {
    expect(monthlyText(SPOTIFY, t, "en-US")).toBeNull();
    const yearly = with_({ price: { amount: "1200.00", currency: "MAD", billingCycle: "ANNUAL" }, monthlyEquivalent: { amount: "100.00", currency: "MAD" } });
    expect(priceText(yearly, t, "en-US")).toBe("1,200.00 MAD · yearly");
    expect(monthlyText(yearly, t, "en-US")).toBe("≈ 100.00 MAD per month");
    expect(monthlyText(with_({ monthlyEquivalent: null, price: { ...yearly.price } }), t, "en-US")).toBeNull();
  });

  it("the renewal date always says where it came from", () => {
    expect(renewalText(SPOTIFY, t, day)).toBe("Renews DAY(2026-12-05) · from your receipt");
    expect(renewalText(with_({ nextRenewalBasis: "USER_PROVIDED" }), t, day)).toContain("you entered it");
    expect(renewalText(with_({ nextRenewalBasis: null }), t, day)).toContain("source not recorded");
    expect(renewalText(with_({ nextRenewal: null, nextRenewalBasis: null }), t, day)).toBe("Renewal date unknown");
  });

  it("a confirmed receipt is a claim, and no device is not 'no usage'", () => {
    expect(stateText(SPOTIFY, t)).toBe("From a receipt you confirmed");
    expect(stateText(with_({ state: "EXPIRED" }), t)).toBe("Status not clear yet");
    expect(coverageText(SPOTIFY, t)).toBe("Usage: no device connected");
    expect(coverageText(with_({ usageCoverage: "UNKNOWN" }), t)).toBe("Usage: not measured yet");
  });

  it("the reminder line uses the due time", () => {
    expect(reminderText(SPOTIFY, t, day)).toBe("Reminder planned for DAY(2026-12-02T09:00:00Z)");
    expect(reminderText(with_({ nextReminder: null }), t, day)).toBeNull();
  });
});

describe("safe action: the most useful missing fact first, never a payment or cancellation", () => {
  it.each<[Partial<ApiSubscription>, string]>([
    [{ price: { amount: null, currency: null, billingCycle: null } }, "ADD_PRICE"],
    [{ nextRenewal: null, nextRenewalBasis: null }, "ADD_RENEWAL_DATE"],
    [{ nextRenewalBasis: null, nextReminder: null }, "CONFIRM_RENEWAL_DATE"],
    [{}, "REMINDER_SET"],
    [{ nextReminder: null }, "NOTHING_TO_DO"],
  ])("%j -> %s", (patch, action) => {
    expect(safeAction(with_(patch))).toBe(action);
  });
});

describe("value check: an unapproved label is never shown", () => {
  const base: ApiValueAssessment = {
    subscriptionId: "sub-1", level: null, evidenceQuality: null, usageMissing: true, provisional: false,
    policyVersion: "value-v1-draft", policyApproved: false, reasons: [], assessedAt: "2026-12-02T02:08:33Z",
    withheldReason: "POLICY_NOT_APPROVED",
  };

  it("withheld", () => expect(valueText(base, t)).toBe("Waiting for team review, not shown yet"));
  it("not assessed", () => expect(valueText({ ...base, withheldReason: "NOT_ASSESSED_YET", policyVersion: null }, t)).toBe("Not done yet"));
  it("approved and provisional", () =>
    expect(valueText({ ...base, withheldReason: null, policyApproved: true, level: "HIGH", provisional: true }, t))
      .toBe("Good value for you · provisional, no usage data"));
});

describe("evidence", () => {
  const evidence: ApiEvidence = {
    id: "ev-1", sourceType: "PASTED_TEXT", eventType: "SUBSCRIPTION_CLAIM", status: "EXTRACTED",
    capturedAt: "2026-12-02T01:58:46Z", documentQuality: null,
    supportingQuotes: { renewalDate: "Next renewal: 2026-12-05", merchant: "Synthetic receipt - Spotify", amount: "Total paid: 59.99 MAD" },
  };

  it("quotes come in a stable field order with translated names", () => {
    expect(quoteRows(evidence, t)).toEqual([
      { field: "Merchant", quote: "Synthetic receipt - Spotify" },
      { field: "Amount", quote: "Total paid: 59.99 MAD" },
      { field: "Renewal date", quote: "Next renewal: 2026-12-05" },
    ]);
    expect(evidenceSourceText(evidence, t)).toBe("Pasted receipt");
    expect(evidenceSourceText({ ...evidence, sourceType: "PROVIDER_API" }, t)).toBe("Other source");
  });
});

describe("helpers", () => {
  it("a calendar date stays on its day in every time zone", () => {
    const d = toLocalDate("2026-12-05");
    expect([d.getFullYear(), d.getMonth(), d.getDate()]).toEqual([2026, 11, 5]);
    expect(toLocalDate("2026-12-02T09:00:00Z").toISOString()).toBe("2026-12-02T09:00:00.000Z");
  });

  it("formatDecimal keeps real decimals and never rounds a price away", () => {
    expect(formatDecimal("110.00", "MAD", "en-US")).toBe("110.00 MAD");
    expect(formatDecimal("9.9999", "MAD", "en-US")).toBe("9.9999 MAD");
    expect(formatDecimal("1299.5", "MAD", "fr-MA")).toMatch(/^1[\s.\u202f]?299,50 MAD$/u); // the thousands separator varies by ICU version
  });

  it("every label key exists in English, French and Arabic", () => {
    for (const lang of ["en", "fr", "ar"] as const) {
      const tr = translator(lang);
      const texts = [
        priceText(SPOTIFY, tr, "en-US"), priceText(with_({ price: { amount: null, currency: null, billingCycle: null } }), tr, "en-US"),
        renewalText(SPOTIFY, tr, day), renewalText(with_({ nextRenewal: null }), tr, day), stateText(SPOTIFY, tr),
        coverageText(SPOTIFY, tr), reminderText(SPOTIFY, tr, day) ?? "",
        ...["ADD_PRICE", "ADD_RENEWAL_DATE", "CONFIRM_RENEWAL_DATE", "REMINDER_SET", "NOTHING_TO_DO"].map((a) => tr(`account.action.${a}`)),
      ];
      expect(texts.filter((x) => x.includes("MISSING:")), lang).toEqual([]);
    }
  });
});
