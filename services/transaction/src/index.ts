// Transaction Service — ARCHITECTURE.md §6.7.

import type { BankingProvider } from "@fortis/banking-provider";
import type { Transaction } from "@fortis/contracts";

export type Enricher = (tx: Transaction) => Promise<Transaction>;

export function createTransactionService(boa: BankingProvider, enrich: Enricher = async (tx) => tx) {
  return {
    async list(accountId: string) {
      const raw = await boa.getTransactions(accountId);
      return Promise.all(raw.map(enrich));
    },
  };
}
