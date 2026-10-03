// BOA Sandbox Provider — testing (ARCHITECTURE.md §9.2).
// TODO: implement against the BOA API contracts once access is granted.

import type { BankingProvider } from "../types.js";

export interface SandboxConfig {
  baseUrl: string;
}

export function createSandboxProvider(config: SandboxConfig): BankingProvider {
  const notImplemented = (method: string) => async (): Promise<never> => {
    throw new Error(`BOA sandbox provider: ${method} not implemented yet (${config.baseUrl})`);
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
