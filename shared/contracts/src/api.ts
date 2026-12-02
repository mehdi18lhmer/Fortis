// JSON returned by the Fortis Spring Boot API (ARCHITECTURE.md §11.1). These mirror the Java records in
// backend/core (SubscriptionView, EvidenceView, ValueAssessmentView, RecommendationView) field for field.
//
// Wire rules (§11.3): money is a DECIMAL STRING ("59.99"), never a float; `null` means UNKNOWN and is
// never the same as 0; dates are "YYYY-MM-DD"; instants are ISO-8601 UTC strings.
// These types are deliberately separate from the older on-device `Subscription` type in index.ts.

/** Billing cycles the backend can store (the on-device model only knows MONTHLY / YEARLY). */
export type ApiBillingCycle =
  | "WEEKLY" | "MONTHLY" | "QUARTERLY" | "SEMIANNUAL" | "ANNUAL" | "BIENNIAL" | "IRREGULAR" | "UNKNOWN";

/** Where a renewal date came from. `null` = not recorded, so Fortis plans no reminder for it. */
export type ApiRenewalBasis = "STATED_ON_EVIDENCE" | "USER_PROVIDED" | "ESTIMATED";

/** §6 subscription states. A receipt the user confirmed is a billing CLAIM: LIKELY. */
export type ApiSubscriptionState =
  | "UNKNOWN" | "POSSIBLE" | "LIKELY" | "CONFIRMED_BILLING" | "TRIAL" | "PAYMENT_FAILED" | "PAUSED"
  | "CANCELLATION_REQUESTED" | "CANCELLED_CONFIRMED" | "EXPIRED";

/** §7.2 coverage labels (only these two exist until usage tracking is built). */
export type ApiUsageCoverage = "UNKNOWN" | "NONE_CONNECTED" | "PARTIAL" | "ADEQUATE_FOR_WINDOW" | "STALE" | "REVOKED";

export interface ApiPrice {
  /** "59.99", or null when unknown. */
  amount: string | null;
  currency: string | null;
  billingCycle: ApiBillingCycle | null;
}

export interface ApiAmount {
  amount: string;
  currency: string;
}

export interface ApiReminder {
  targetDate: string;
  leadDays: number;
  dueAt: string;
  state: "QUEUED" | "SENT";
}

/** GET /v1/subscriptions and GET /v1/subscriptions/{id}. */
export interface ApiSubscription {
  id: string;
  merchant: string;
  plan: string | null;
  price: ApiPrice;
  /** From the latest analysis; null when it could not be computed (unknown amount or cycle). */
  monthlyEquivalent: ApiAmount | null;
  nextRenewal: string | null;
  nextRenewalBasis: ApiRenewalBasis | null;
  state: ApiSubscriptionState;
  evidenceCount: number;
  lastVerifiedAt: string | null;
  nextReminder: ApiReminder | null;
  usageCoverage: ApiUsageCoverage;
}

/** GET /v1/subscriptions/{id}/evidence — provenance and supporting quotes, never the raw text. */
export interface ApiEvidence {
  id: string;
  sourceType: string;
  eventType: string;
  status: string;
  capturedAt: string;
  documentQuality: string | null;
  /** Field ("merchant", "amount", "renewalDate", …) -> the receipt words that support it. */
  supportingQuotes: Record<string, string>;
}

/** GET /v1/subscriptions/{id}/value-assessment. `level` is null while withheld. */
export interface ApiValueAssessment {
  subscriptionId: string;
  level: "HIGH" | "MODERATE" | "LOW" | "INSUFFICIENT_EVIDENCE" | null;
  evidenceQuality: "COMPLETE" | "PARTIAL" | "INSUFFICIENT" | null;
  usageMissing: boolean;
  provisional: boolean;
  policyVersion: string | null;
  policyApproved: boolean;
  reasons: string[];
  assessedAt: string | null;
  withheldReason: "POLICY_NOT_APPROVED" | "NOT_ASSESSED_YET" | null;
}

/** GET /v1/recommendations — only suggestions approved for users. */
export interface ApiRecommendation {
  id: string;
  subscriptionId: string;
  merchant: string;
  action: "KEEP" | "REVIEW" | "DOWNGRADE" | "COMPARE_ALTERNATIVE" | "CONSIDER_CANCELLATION";
  explanation: string;
  reasonCodes: string[];
  requiresUserApproval: boolean;
  writtenBy: "TEMPLATE" | "MODEL";
  createdAt: string;
}

/** RFC 9457 problem details, the body of every API error. */
export interface ApiProblem {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  errors?: { field: string; message: string }[];
}
