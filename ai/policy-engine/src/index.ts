// AI Policy Engine — ARCHITECTURE.md §8.4.
// Golden rule: AI prepares, humans confirm. AI never executes money movement.

import type { Actor, Money } from "@fortis/contracts";

export type PolicyDecision =
  | { effect: "allow" }
  | { effect: "require_confirmation"; stepUp: "none" | "biometric" | "strong_risk_flow" }
  | { effect: "deny"; reason: string };

export type AiAction =
  | { kind: "read"; tool: string }
  | { kind: "prepare_transfer"; amount: Money }
  | { kind: "execute_transfer"; amount: Money }
  | { kind: "modify_kyc" }
  | { kind: "override_fraud" }
  | { kind: "modify_audit_log" }
  | { kind: "disable_controls" };

/** Transfers above this (minor units) need the stronger risk flow. TODO: confirm with Risk. */
export const LARGE_TRANSFER_THRESHOLD = 1_000_000; // 10,000 MAD

export function evaluate(actor: Actor, action: AiAction): PolicyDecision {
  switch (action.kind) {
    case "read":
      return { effect: "allow" };
    case "prepare_transfer":
      return actor.kind === "customer"
        ? { effect: "allow" }
        : { effect: "deny", reason: "Only the account owner can prepare a transfer" };
    case "execute_transfer":
      // The AI hands off to the deterministic Payments flow; it never executes itself.
      return {
        effect: "require_confirmation",
        stepUp: action.amount.amount > LARGE_TRANSFER_THRESHOLD ? "strong_risk_flow" : "biometric",
      };
    case "modify_kyc":
    case "override_fraud":
    case "modify_audit_log":
    case "disable_controls":
      return { effect: "deny", reason: `AI may not ${action.kind.replaceAll("_", " ")}` };
  }
}
