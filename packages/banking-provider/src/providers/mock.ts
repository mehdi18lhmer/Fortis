// Mock BOA Provider — development, full feature parity (ARCHITECTURE.md §9.2).

import type { Account, Card, KycStatus, Transaction, TransferResult } from "@fortis/contracts";
import type { BankingProvider } from "../types.js";

const mad = (amount: number) => ({ amount, currency: "MAD" as const });

export function createMockProvider(): BankingProvider {
  const accounts = new Map<string, Account>([
    [
      "cust_demo",
      {
        id: "acc_demo",
        customerId: "cust_demo",
        boaAccountRef: "BOA-0001",
        iban: "MA64011519000001205000534921",
        rib: "011519000001205000534921",
        status: "ACTIVE",
        currency: "MAD",
      },
    ],
  ]);
  const balances = new Map([["acc_demo", 1_254_050]]);
  const transactions: Transaction[] = [
    { id: "tx_1", accountId: "acc_demo", rawDescription: "MARJANE MARKET 21993 CASA", amount: mad(45_620), direction: "DEBIT", bookedAt: "2026-10-01T18:12:00Z" },
    { id: "tx_2", accountId: "acc_demo", rawDescription: "VIR SALAIRE SEPT", amount: mad(950_000), direction: "CREDIT", bookedAt: "2026-09-30T08:00:00Z" },
    { id: "tx_3", accountId: "acc_demo", rawDescription: "INWI RECHARGE 0661", amount: mad(5_000), direction: "DEBIT", bookedAt: "2026-09-29T12:30:00Z" },
  ];
  const cards = new Map<string, Card>([
    [
      "card_demo",
      {
        id: "card_demo",
        customerId: "cust_demo",
        processorToken: "tok_mock_4242",
        last4: "4242",
        type: "VIRTUAL",
        status: "ACTIVE",
        limits: { dailySpend: mad(500_000), monthlySpend: mad(2_000_000), atmDaily: mad(300_000) },
        controls: { online: true, contactless: true, international: false },
      },
    ],
  ]);
  const transfers = new Map<string, TransferResult>();
  const kyc = new Map<string, KycStatus>([["cust_demo", "VERIFIED"]]);

  const must = <T>(value: T | undefined, what: string): T => {
    if (value === undefined) throw new Error(`Mock BOA: ${what} not found`);
    return value;
  };

  return {
    async getAccount(customerId) {
      return must(accounts.get(customerId), `account for ${customerId}`);
    },
    async getBalance(accountId) {
      const amount = must(balances.get(accountId), `balance for ${accountId}`);
      return { accountId, available: mad(amount), current: mad(amount), asOf: new Date().toISOString() };
    },
    async getTransactions(accountId) {
      return transactions.filter((t) => t.accountId === accountId);
    },
    async createTransfer(request) {
      // Idempotency: same key returns the same result (ARCHITECTURE.md §6.5).
      const existing = transfers.get(request.idempotencyKey);
      if (existing) return existing;
      const balance = balances.get(request.fromAccountId) ?? 0;
      const result: TransferResult =
        balance < request.amount.amount
          ? { transferId: crypto.randomUUID(), status: "FAILED", failureReason: "INSUFFICIENT_FUNDS" }
          : { transferId: crypto.randomUUID(), status: "COMPLETED" };
      if (result.status === "COMPLETED") balances.set(request.fromAccountId, balance - request.amount.amount);
      transfers.set(request.idempotencyKey, result);
      return result;
    },
    async getTransfer(transferId) {
      return must([...transfers.values()].find((t) => t.transferId === transferId), `transfer ${transferId}`);
    },
    async getCards(customerId) {
      return [...cards.values()].filter((c) => c.customerId === customerId);
    },
    async freezeCard(cardId) {
      const card = must(cards.get(cardId), `card ${cardId}`);
      card.status = "FROZEN";
      return card;
    },
    async unfreezeCard(cardId) {
      const card = must(cards.get(cardId), `card ${cardId}`);
      card.status = "ACTIVE";
      return card;
    },
    async updateCardLimits(cardId, limits) {
      const card = must(cards.get(cardId), `card ${cardId}`);
      card.limits = limits;
      return card;
    },
    async submitKyc(customerId) {
      kyc.set(customerId, "PENDING_REVIEW");
      return "PENDING_REVIEW";
    },
    async getKycStatus(customerId) {
      return kyc.get(customerId) ?? "NOT_STARTED";
    },
  };
}
