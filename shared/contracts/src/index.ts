// Shared domain types — used by every app, service, and the BankingProvider.
// BOA is the source of truth for accounts and balances (ARCHITECTURE.md §6.4).

export type Currency = "MAD" | "EUR" | "USD";
export type Language = "ar" | "fr" | "en";

export interface Money {
  /** Minor units (centimes) to avoid floating-point errors. */
  amount: number;
  currency: Currency;
}

export type AccountStatus = "ACTIVE" | "RESTRICTED" | "BLOCKED" | "CLOSED";

export interface Account {
  id: string;
  customerId: string;
  /** Reference in BOA core banking. */
  boaAccountRef: string;
  iban: string;
  rib: string;
  status: AccountStatus;
  currency: Currency;
}

export interface Balance {
  accountId: string;
  available: Money;
  current: Money;
  asOf: string;
}

export type TransactionDirection = "DEBIT" | "CREDIT";

export interface Transaction {
  id: string;
  accountId: string;
  /** Raw description from BOA, e.g. "MARJANE MARKET 21993 CASA". */
  rawDescription: string;
  amount: Money;
  direction: TransactionDirection;
  bookedAt: string;
  /** Fortis enrichment (ARCHITECTURE.md §8.6). */
  enrichment?: {
    merchant?: string;
    category?: string;
    location?: string;
  };
}

// Payments state machine (ARCHITECTURE.md §6.5)
export type TransferStatus =
  | "DRAFT"
  | "PENDING_AUTH"
  | "SUBMITTED"
  | "COMPLETED"
  | "FAILED"
  | "REJECTED";

export interface TransferRequest {
  /** Required on every create — payments are idempotent. */
  idempotencyKey: string;
  fromAccountId: string;
  toIban: string;
  beneficiaryName: string;
  amount: Money;
  reference?: string;
}

export interface TransferResult {
  transferId: string;
  status: TransferStatus;
  failureReason?: string;
}

export type CardType = "VIRTUAL" | "PHYSICAL";
export type CardStatus = "ACTIVE" | "FROZEN" | "ORDERED" | "BLOCKED" | "EXPIRED";

/** Tokenized card — never the full PAN/CVV/PIN (ARCHITECTURE.md §6.6). */
export interface Card {
  id: string;
  customerId: string;
  processorToken: string;
  last4: string;
  type: CardType;
  status: CardStatus;
  limits: CardLimits;
  controls: CardControls;
}

export interface CardLimits {
  dailySpend: Money;
  monthlySpend: Money;
  atmDaily: Money;
}

export interface CardControls {
  online: boolean;
  contactless: boolean;
  international: boolean;
}

export type KycStatus = "NOT_STARTED" | "PENDING_REVIEW" | "VERIFIED" | "REJECTED";

export interface KycSubmission {
  cinNumber: string;
  cinFrontDocumentKey: string;
  cinBackDocumentKey: string;
  selfieDocumentKey: string;
  livenessPassed: boolean;
}

// Roles for RBAC (ARCHITECTURE.md §4.1, §11)
export type AdminRole =
  | "SUPPORT_AGENT"
  | "KYC_ANALYST"
  | "FRAUD_ANALYST"
  | "OPERATIONS_MANAGER"
  | "AUDITOR"
  | "ADMIN";

export type Actor =
  | { kind: "customer"; customerId: string }
  | { kind: "admin"; adminId: string; roles: AdminRole[] }
  | { kind: "system"; service: string };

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
