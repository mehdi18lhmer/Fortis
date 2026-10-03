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
