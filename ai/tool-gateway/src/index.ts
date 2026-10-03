// AI Tool Gateway — ARCHITECTURE.md §8.3.
// LLMs only call these whitelisted, typed tools. No raw SQL, no unrestricted reads.
// Every call is scoped to the caller, checked by the Policy Engine, and audited.

import type { Actor } from "@fortis/contracts";
import { evaluate, type AiAction, type PolicyDecision } from "@fortis/ai-policy-engine";

export const CUSTOMER_TOOLS = [
  "getBalance",
  "getTransactions",
  "searchTransactions",
  "getSpendingSummary",
  "findRecipient",
  "prepareTransfer",
  "getCards",
  "explainTransaction",
  "getBills",
  "contactSupport",
] as const;

/** Read-only investigation tools for the Admin Operations AI Agent (§8.8). */
export const ADMIN_TOOLS = [
  "getCustomerOverview",
  "getKycCase",
  "getRecentTransferAttempts",
  "getRiskFlags",
  "getAccountRestrictions",
  "getServiceErrors",
  "getSupportHistory",
  "getFraudCase",
  "searchKnowledgeBase",
] as const;

export type ToolName = (typeof CUSTOMER_TOOLS)[number] | (typeof ADMIN_TOOLS)[number];

export interface ToolCall {
  actor: Actor;
  tool: ToolName;
  input: unknown;
}

export interface ToolHandler {
  (call: ToolCall): Promise<unknown>;
}

export interface AuditSink {
  record(entry: { actor: Actor; tool: ToolName; decision: PolicyDecision; at: string }): Promise<void>;
}

export function createToolGateway(handlers: Partial<Record<ToolName, ToolHandler>>, audit: AuditSink) {
  return {
    async call(call: ToolCall): Promise<unknown> {
      const allowed: readonly string[] = call.actor.kind === "admin" ? ADMIN_TOOLS : CUSTOMER_TOOLS;
      if (!allowed.includes(call.tool)) throw new Error(`Tool ${call.tool} is not allowed for ${call.actor.kind}`);

      const action: AiAction =
        call.tool === "prepareTransfer"
          ? { kind: "prepare_transfer", amount: (call.input as { amount: { amount: number; currency: "MAD" } }).amount }
          : { kind: "read", tool: call.tool };
      const decision = evaluate(call.actor, action);
      await audit.record({ actor: call.actor, tool: call.tool, decision, at: new Date().toISOString() });
      if (decision.effect === "deny") throw new Error(decision.reason);

      const handler = handlers[call.tool];
      if (!handler) throw new Error(`Tool ${call.tool} has no handler yet`);
      return handler(call);
    },
  };
}
