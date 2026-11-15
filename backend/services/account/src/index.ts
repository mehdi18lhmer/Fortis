// Account Service — ARCHITECTURE.md §6.4.
// BOA is the source of truth for balances and account state; Fortis never owns the ledger.

import type { BankingProvider } from "@fortis/banking-provider";

export function createAccountService(boa: BankingProvider) {
  return {
    async getOverview(customerId: string) {
      const account = await boa.getAccount(customerId);
      const balance = await boa.getBalance(account.id);
      return { account, balance };
    },
  };
}
