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

/** GET /v1/subscriptions/overlaps — subscriptions that MAY do the same job (backend Overlaps, a fixed category list). */
export interface ApiOverlaps {
  mappingVersion: string;
  overlaps: ApiOverlap[];
}

export interface ApiOverlap {
  /** SAME_SERVICE: several plans of one service. SAME_JOB: different services in one category. */
  kind: "SAME_SERVICE" | "SAME_JOB";
  category: "MUSIC_STREAMING" | "VIDEO_STREAMING" | "CLOUD_STORAGE" | "AI_ASSISTANT" | null;
  job: string | null;
  members: { subscriptionId: string; merchant: string; plan: string | null; monthly: string | null; currency: string | null }[];
  /** One entry per currency, never converted; only members with a known monthly amount. */
  monthlyTotals: { currency: string; monthly: string }[];
  /** False when a member's monthly amount is unknown: the totals are then a minimum. */
  totalComplete: boolean;
  key: string;
}

/** POST /v1/chat/messages — omit sessionId to start a new conversation. */
export interface ApiChatRequest {
  sessionId?: string;
  message: string; // 1..2000 characters
}

/** 200 answer of POST /v1/chat/messages. */
export interface ApiChatReply {
  sessionId: string;
  messageId: string;
  answer: string;
  toolsUsed: string[]; // the Fortis facts the answer is based on
  fallback: boolean; // true: the assistant could not answer; show a localized "try later" instead of `answer`
  createdAt: string;
  actions: ApiChatAction[]; // buttons under the answer (ADR 0009); empty on a fallback
}

/**
 * A button under an answer that lets the user ask another agent to work (ADR 0009). Chosen by the backend
 * from the answer's tool results by fixed rules, never by the model; only the user's tap starts anything.
 */
export type ApiChatAction =
  | { type: "CHECK_OFFICIAL_PRICE"; subscriptionId: string; label: string | null; count: null }
  | { type: "REVIEW_DISCOVERIES"; subscriptionId: null; label: null; count: number }
  | { type: "ADD_RECEIPT"; subscriptionId: null; label: null; count: null };

/** 200 answer of GET /v1/chat/sessions/latest: the conversation to show again (empty when there is none). */
export interface ApiChatHistory {
  sessionId: string | null;
  retentionUntil: string | null; // Fortis deletes the conversation then
  messages: {
    id: string;
    role: "USER" | "ASSISTANT";
    text: string;
    toolsUsed: string[];
    fallback: boolean;
    createdAt: string;
  }[];
}

/**
 * POST /v1/voice/calls (ADR 0010): start a voice call with Fori through Vapi. Needs the VOICE / CHAT consent.
 * Omit sessionId to start a new conversation; the spoken questions and answers are kept in it like typed ones.
 */
export interface ApiVoiceCallRequest {
  sessionId?: string;
  language: "en" | "fr" | "ar";
}

/** 201 answer of POST /v1/voice/calls. The app gives `voiceToken` to Vapi in the call's assistant metadata. */
export interface ApiVoiceCall {
  voiceToken: string;
  expiresAt: string;
}

/** A verified, official, unexpired plan price in one country (GET /v1/explore/services). */
export interface ApiPlanPrice {
  plan: string | null;
  amount: string; // decimal string, e.g. "39.99"
  currency: string;
  billingCycle: string;
  taxTreatment: "INCLUDED" | "EXCLUDED" | "NOT_APPLICABLE" | "UNKNOWN";
  sourceUrl: string;
  retrievedAt: string;
  verifiedAt: string;
  expiresAt: string;
}

/** One curated service on the Explore screen: region, verification date and source always visible. */
export interface ApiExploreService {
  id: string;
  name: string;
  category: string;
  regions: string[];
  description: string | null;
  availability: "AVAILABLE" | "LIMITED" | "UNKNOWN";
  catalogVerifiedAt: string;
  stale: boolean; // the catalog check is old: show "may be out of date"
  catalogSource: string;
  matchesInterests: boolean;
  prices: ApiPlanPrice[]; // empty when no country was asked
}

/** GET /v1/explore/services?category&country&q&lang&page&size */
export interface ApiExplorePage {
  items: ApiExploreService[];
  page: number;
  size: number;
  hasMore: boolean;
  pricingCountry: string | null;
}

/** POST /v1/recommendations/{id}/feedback — at least one field. Stored only: changes no label or subscription. */
export interface ApiRecommendationFeedbackRequest {
  helpfulness?: 1 | 2 | 3 | 4 | 5;
  correctedValueLevel?: "HIGH" | "MODERATE" | "LOW";
  userReportedAction?:
    | "KEPT" | "REVIEWED" | "DOWNGRADED" | "CANCEL_REQUESTED" | "CANCELLED_REPORTED" | "REPLACED" | "NO_ACTION" | "OTHER";
  comments?: string; // max 2000 characters
}

/** 201 answer of POST /v1/recommendations/{id}/feedback. */
export interface ApiRecommendationFeedback {
  id: string;
  recommendationId: string;
  helpfulness: number | null;
  correctedValueLevel: "HIGH" | "MODERATE" | "LOW" | null;
  userReportedAction: string | null;
  comments: string | null;
  createdAt: string;
}

/** RFC 9457 problem details, the body of every API error. */
export interface ApiProblem {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  errors?: { field: string; message: string }[];
  /** 403 consent-required: the consent to ask for, and the consent text version to show. */
  sourceType?: string;
  purpose?: string;
  policyVersion?: string;
  /** 409 consent-policy-outdated: the consent text version the server accepts now. */
  currentPolicyVersion?: string;
}

// ---- Writing (§18: receipt -> discovery -> confirm; §9.1 questionnaire) ----------------------------

/** POST /v1/evidence/receipts (body) — the key makes a retried send harmless. */
export interface ApiReceiptRequest {
  /** 8–100 characters from [A-Za-z0-9._:-]; the SAME key for every retry of the same text. */
  idempotencyKey: string;
  text: string;
}

/** POST /v1/evidence/receipts and GET /v1/evidence/receipts/{id}. */
export interface ApiReceipt {
  receiptId: string;
  /** RECEIVED (waiting) -> EXTRACTED (proposal ready) / NEEDS_REVIEW (merchant unknown) / INVALID (not a receipt). */
  status: "RECEIVED" | "EXTRACTED" | "NEEDS_REVIEW" | "INVALID" | "REDACTED";
  receivedAt: string;
}

/** The fields a discovery can propose (app names; the backend stores snake_case). */
export interface ApiDiscoveryFields {
  merchant?: string;
  plan?: string;
  /** Decimal string, e.g. "59.99". */
  amount?: string;
  currency?: string;
  billingCycle?: ApiBillingCycle;
  /** "YYYY-MM-DD". */
  renewalDate?: string;
}

export type ApiDiscoveryField = keyof ApiDiscoveryFields;

/** GET /v1/discoveries — what the Discovery Agent PROPOSED, waiting for the user. */
export interface ApiDiscovery {
  id: string;
  evidenceId: string | null;
  /** Only the fields the checks accepted. */
  fields: ApiDiscoveryFields;
  /** The receipt words that support each accepted field. */
  evidenceQuotes: Partial<Record<ApiDiscoveryField, string>>;
  /** Fields not found, or refused by the checks. */
  unknownFields: ApiDiscoveryField[];
  quality: "COMPLETE" | "PARTIAL" | "AMBIGUOUS";
  reviewStatus: "PENDING_USER_REVIEW" | "CONFIRMED" | "CORRECTED" | "REJECTED" | "EXPIRED";
  createdAt: string;
}

/** POST /v1/discoveries/{id}/confirm (optional body): only the fields the user changed. */
export type ApiDiscoveryCorrections = ApiDiscoveryFields;

/** Answer of confirm / reject. */
export interface ApiReviewResult {
  subscriptionId: string | null;
  reviewStatus: "CONFIRMED" | "CORRECTED" | "REJECTED";
}

/** §9.1 answers. null = not answered (never a default score). */
export interface ApiQuestionnaireAnswers {
  importance: number | null;
  satisfaction: number | null;
  affordability: "COMFORTABLE" | "MANAGEABLE" | "STRETCH" | "UNAFFORDABLE" | null;
  replaceability: "EASY" | "MODERATE" | "HARD" | null;
  purpose: "PERSONAL" | "HOUSEHOLD" | "WORK" | "STUDY" | "OTHER" | null;
  notes: string | null;
}

/** GET / PUT /v1/subscriptions/{id}/questionnaire. */
export interface ApiQuestionnaire {
  subscriptionId: string;
  questionnaireVersion: string;
  answers: ApiQuestionnaireAnswers;
  /** null = never answered. */
  answeredAt: string | null;
}

// ---- Consent (POST / DELETE / GET /v1/consents; Java: ConsentRequest, ConsentView) ----------------

/** Sources a user can consent to. (The database also knows CATALOG and OTHER; the API refuses them.) */
export type ApiConsentSource = "EMAIL_RECEIPT" | "DOCUMENT_UPLOAD" | "ANDROID_USAGE" | "PROVIDER_API" | "VOICE" | "PUSH_NOTIFICATION";

/** What Fortis may do with the data. TRAINING is refused until an approved purpose exists (§20). */
export type ApiConsentPurpose =
  | "DISCOVERY" | "USAGE_MONITORING" | "VALUE_ASSESSMENT" | "RECOMMENDATIONS" | "NOTIFICATIONS" | "CHAT";

/** Body of POST /v1/consents. `policyVersion` = the consent text the user saw (from GET /v1/consents). */
export interface ApiConsentRequest {
  sourceType: ApiConsentSource;
  purpose: ApiConsentPurpose;
  /** Optional details of what is allowed; a JSON object (empty = the whole source). */
  scope?: Record<string, unknown>;
  policyVersion: string;
}

/** 201 = new consent, 200 = the same consent was already active. A revoked consent is kept as history. */
export interface ApiConsent {
  id: string;
  sourceType: ApiConsentSource;
  purpose: ApiConsentPurpose;
  scope: Record<string, unknown>;
  policyVersion: string;
  grantedAt: string;
  /** null while active. */
  revokedAt: string | null;
  active: boolean;
}

/** GET /v1/consents: the consent text version to show, and the user's consents (newest first). */
export interface ApiConsentList {
  policyVersion: string;
  consents: ApiConsent[];
}

/** Usage intake v1: Android collector supplies only explicitly selected app/day aggregates. */
export interface ApiUsageApp { serviceId: string; subscriptionId: string }
export interface ApiDeviceRegistration {
  platform: "ANDROID";
  timeZone: string;
  monitoringStartedOn: string;
  apps: ApiUsageApp[];
}
/** Keep deviceToken in secure device storage; it is returned only at registration. */
export interface ApiRegisteredDevice { deviceId: string; deviceToken: string }
export interface ApiUsageDevice {
  id: string;
  platform: string;
  timeZone: string | null;
  monitoringStartedOn: string | null;
  lastSeenAt: string | null;
  revokedAt: string | null;
}
export interface ApiDeviceList { devices: ApiUsageDevice[] }
export interface ApiDailyUsageEvent {
  eventId: string;
  serviceId: string;
  day: string;
  observedSeconds: number;
  dayCoverage: "FULL_DAY" | "PARTIAL_DAY";
}
/** POST /v1/usage/daily also requires X-Fortis-Device-Token and the user's login. */
export interface ApiDailyUsageBatch { deviceId: string; events: ApiDailyUsageEvent[] }
export interface ApiUsageAccepted { accepted: number; duplicates: number }
export interface ApiUsageDeviceSummary {
  source: "ANDROID_USAGE_STATS";
  device_id: string;
  time_zone: string;
  time_zone_matches_window: boolean;
  coverage_state: string;
  observed_seconds_total: number | null;
  active_days: number | null;
  observed_days: number;
  full_days: number;
  partial_days: number;
  verified_zero_days: number;
  partial_zero_days: number;
  missing_days: number;
  not_monitored_days: number;
}
export interface ApiUsageServiceSummary {
  service_id: string;
  coverage_state: string;
  limitations: string[];
  devices: ApiUsageDeviceSummary[];
  cross_device: {
    total_is_exact: boolean;
    exact_seconds: number | null;
    lower_bound_seconds: number | null;
    upper_bound_seconds: number | null;
    assumption: string;
  };
}
/** Last 30 completed days. Coverage describes that historical window; monitoringEnabled is current. */
export interface ApiSubscriptionUsage {
  subscriptionId: string;
  start: string;
  end: string;
  timeZone: string;
  monitoringEnabled: boolean;
  selections: ApiUsageApp[];
  coverage: "NONE_CONNECTED" | "SEE_SERVICES";
  services: ApiUsageServiceSummary[];
  note: string;
}
