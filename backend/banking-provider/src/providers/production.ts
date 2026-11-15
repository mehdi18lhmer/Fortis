// BOA Production Provider — live (ARCHITECTURE.md §9.2).
// TODO: implement against the BOA API contracts once access is granted.

import type { BankingProvider } from "../types.js";

export interface ProductionConfig {
  baseUrl: string;
}

export function createProductionProvider(config: ProductionConfig): BankingProvider {
  const notImplemented = (method: string) => async (): Promise<never> => {
    throw new Error(`BOA production provider: ${method} not implemented yet (${config.baseUrl})`);
  };
  return {
    getAccount: notImplemented("getAccount"),
    getBalance: notImplemented("getBalance"),
    getTransactions: notImplemented("getTransactions"),
    createTransfer: notImplemented("createTransfer"),
    getTransfer: notImplemented("getTransfer"),
    getCards: notImplemented("getCards"),
    freezeCard: notImplemented("freezeCard"),
    unfreezeCard: notImplemented("unfreezeCard"),
    updateCardLimits: notImplemented("updateCardLimits"),
    submitKyc: notImplemented("submitKyc"),
    getKycStatus: notImplemented("getKycStatus"),
  };
}
