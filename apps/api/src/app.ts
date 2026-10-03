// Fortis API — the only entry point clients use (ARCHITECTURE.md §5).
// Clients never reach BOA directly. Runs as a modular monolith: each service is a
// workspace package with its own boundary, so it can be split out later (§14 item 2).

import Fastify from "fastify";
import { createAccountService } from "@fortis/account";
import { classify } from "@fortis/ai-transaction-classification";
import { createBankingProvider } from "@fortis/banking-provider";
import { createTransactionService } from "@fortis/transaction";

export function buildApp() {
  const app = Fastify({ logger: true });
  const boa = createBankingProvider();
  const accounts = createAccountService(boa);
  const transactions = createTransactionService(boa, classify);

  app.get("/health", async () => ({ status: "ok" }));

  // TODO: replace the demo customer with the authenticated customer from Identity.
  app.get("/v1/me/account", async () => accounts.getOverview("cust_demo"));
  app.get("/v1/me/transactions", async () => {
    const { account } = await accounts.getOverview("cust_demo");
    return transactions.list(account.id);
  });

  return app;
}
