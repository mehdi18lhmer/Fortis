// Banking Provider Abstraction Layer — ARCHITECTURE.md §9.
// The provider is chosen by config (BANKING_PROVIDER), never by code changes.

import { createMockProvider } from "./providers/mock.js";
import { createProductionProvider } from "./providers/production.js";
import { createSandboxProvider } from "./providers/sandbox.js";
import type { BankingProvider, BankingProviderKind } from "./types.js";

export type { BankingProvider, BankingProviderKind } from "./types.js";
export { createMockProvider, createProductionProvider, createSandboxProvider };

export function createBankingProvider(
  kind: BankingProviderKind = (process.env.BANKING_PROVIDER as BankingProviderKind) ?? "mock",
): BankingProvider {
  switch (kind) {
    case "mock":
      return createMockProvider();
    case "sandbox":
      return createSandboxProvider({ baseUrl: process.env.BOA_SANDBOX_BASE_URL ?? "" });
    case "production":
      return createProductionProvider({ baseUrl: process.env.BOA_PRODUCTION_BASE_URL ?? "" });
  }
}
