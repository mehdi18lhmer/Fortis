// AI Transaction Classification — ARCHITECTURE.md §8.6.
// Rules first (fast, deterministic); the LLM handles what the rules miss (TODO).

import type { Transaction } from "@fortis/contracts";

const RULES: { match: RegExp; merchant: string; category: string }[] = [
  { match: /MARJANE/i, merchant: "Marjane", category: "Groceries" },
  { match: /CARREFOUR/i, merchant: "Carrefour", category: "Groceries" },
  { match: /INWI/i, merchant: "inwi", category: "Mobile top-up" },
  { match: /MAROC TELECOM|IAM/i, merchant: "Maroc Telecom", category: "Mobile top-up" },
  { match: /SALAIRE/i, merchant: "Salary", category: "Income" },
];

const CITIES: Record<string, string> = { CASA: "Casablanca", RABAT: "Rabat", RBT: "Rabat", MARRAKECH: "Marrakech", TANGER: "Tangier" };

export async function classify(tx: Transaction): Promise<Transaction> {
  const rule = RULES.find((r) => r.match.test(tx.rawDescription));
  const cityToken = tx.rawDescription.toUpperCase().split(/\s+/).find((t) => t in CITIES);
  return {
    ...tx,
    enrichment: {
      merchant: rule?.merchant,
      category: rule?.category,
      location: cityToken ? CITIES[cityToken] : undefined,
    },
  };
}
