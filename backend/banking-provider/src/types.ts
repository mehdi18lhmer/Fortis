// Banking Provider Abstraction Layer — ARCHITECTURE.md §9.
// No service calls BOA directly; everything goes through BankingProvider.

import type {
  Account,
  Balance,
  Card,
  CardLimits,
  KycStatus,
  KycSubmission,
  Transaction,
  TransferRequest,
  TransferResult,
} from "@fortis/contracts";

export interface BankingProvider {
  // Accounts / Balance
  getAccount(customerId: string): Promise<Account>;
  getBalance(accountId: string): Promise<Balance>;

  // Transactions
  getTransactions(accountId: string): Promise<Transaction[]>;

  // Transfers
  createTransfer(request: TransferRequest): Promise<TransferResult>;
  getTransfer(transferId: string): Promise<TransferResult>;

  // Cards
  getCards(customerId: string): Promise<Card[]>;
  freezeCard(cardId: string): Promise<Card>;
  unfreezeCard(cardId: string): Promise<Card>;
  updateCardLimits(cardId: string, limits: CardLimits): Promise<Card>;

  // KYC
  submitKyc(customerId: string, kyc: KycSubmission): Promise<KycStatus>;
  getKycStatus(customerId: string): Promise<KycStatus>;
}

export type BankingProviderKind = "mock" | "sandbox" | "production";
