// The mobile app talks only to the Fortis API, never to BOA (ARCHITECTURE.md §5).
import type { Account, Balance, Transaction } from "@fortis/contracts";

const BASE_URL = process.env.EXPO_PUBLIC_API_URL ?? "http://localhost:4000";

async function get<T>(path: string): Promise<T> {
  const res = await fetch(`${BASE_URL}${path}`);
  if (!res.ok) throw new Error(`API ${path} failed: ${res.status}`);
  return res.json() as Promise<T>;
}

export const api = {
  getAccount: () => get<{ account: Account; balance: Balance }>("/v1/me/account"),
  getTransactions: () => get<Transaction[]>("/v1/me/transactions"),
};







