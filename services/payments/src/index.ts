// Payments Service — ARCHITECTURE.md §6.5.
// Every payment: idempotent, risk-checked, step-up authenticated, state-machine driven.

import type { TransferStatus } from "@fortis/contracts";

const TRANSITIONS: Record<TransferStatus, TransferStatus[]> = {
  DRAFT: ["PENDING_AUTH", "REJECTED"],
  PENDING_AUTH: ["SUBMITTED", "REJECTED"],
  SUBMITTED: ["COMPLETED", "FAILED"],
  COMPLETED: [],
  FAILED: [],
  REJECTED: [],
};

export function canTransition(from: TransferStatus, to: TransferStatus): boolean {
  return TRANSITIONS[from].includes(to);
}

export function assertTransition(from: TransferStatus, to: TransferStatus): void {
  if (!canTransition(from, to)) throw new Error(`Invalid transfer transition ${from} → ${to}`);
}
