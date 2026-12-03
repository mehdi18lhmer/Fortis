// Shared domain types for the Fortis mobile app (ARCHITECTURE.md §7).

export type Currency = "MAD" | "EUR" | "USD";
export type Language = "ar" | "fr" | "en";

export interface Money {
  /** Minor units (centimes) to avoid floating-point errors. */
  amount: number;
  currency: Currency;
}

// Subscriptions — the mobile app's first release (ARCHITECTURE.md §2.2, §8.5).
// Subscriptions are found from receipts the customer shares; Fortis only saves
// what the customer confirms (AI prepares, humans confirm — §15 rule 6).

export type BillingCycle = "MONTHLY" | "YEARLY";

export type SubscriptionCategory = "DESIGN" | "STREAMING" | "MUSIC" | "VIDEO" | "PRODUCTIVITY" | "OTHER";

/** What, if anything, the customer should look at for this subscription. */
export type SubscriptionReview = "NONE" | "REVIEW_SUGGESTED" | "CONFIRM_PLAN";

export type ReceiptSource = "FORWARDED_EMAIL" | "GMAIL" | "UPLOAD" | "PASTED_TEXT";

export type UsageSurface = "PHONE" | "DESKTOP" | "WEB" | "TV";

export interface SubscriptionUsage {
  /** Length of the usage window, in days (the app shows the last 30). */
  windowDays: number;
  /** Minutes of use per day, oldest first; `windowDays` entries. */
  dailyMinutes: number[];
  /** Surfaces Fortis can see. */
  tracked: UsageSurface[];
  /** Surfaces the app runs on that Fortis cannot see yet. */
  untracked: UsageSurface[];
}

export interface Subscription {
  id: string;
  merchant: string;
  plan: string;
  /** Display name, e.g. "Canva Pro". */
  name: string;
  price: Money;
  cycle: BillingCycle;
  /** ISO date of the next charge. */
  nextRenewalAt: string;
  categories: SubscriptionCategory[];
  review: SubscriptionReview;
  source: ReceiptSource;
  /** Original receipt text, when the customer shared one. */
  receiptText?: string;
  /** ISO date of the reminder the customer asked for, if any. */
  reminderAt?: string;
  /** Null when no usage source is connected for this app. */
  usage: SubscriptionUsage | null;
}

export type SubscriptionAlertKind = "RENEWAL" | "FOUND" | "NEEDS_INFO" | "SAVED";

export interface SubscriptionAlert {
  id: string;
  kind: SubscriptionAlertKind;
  subscriptionId: string;
  createdAt: string;
  read: boolean;
}

/** A plan the customer can pick when Fortis needs to confirm which one they have. */
export interface PlanOption {
  id: string;
  name: string;
  price: Money;
  cycle: BillingCycle;
}

export * from "./api";
