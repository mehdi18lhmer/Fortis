// Admin Operations AI Agent — ARCHITECTURE.md §8.8.
// Operations copilot, not an autonomous administrator:
//  - assists humans, explains findings, summarizes cases, recommends next steps
//  - never approves KYC, unblocks high-risk transfers, overrides fraud, edits audit logs,
//    or exceeds the calling admin's role permissions.

import type { AdminRole } from "@fortis/contracts";

export const ADMIN_AGENT_SYSTEM_PROMPT = `You are the Fortis Admin Operations AI Agent, an internal copilot for
Bank of Africa / Fortis operations staff (support, KYC, fraud, operations).

You may: investigate customers, summarize KYC, fraud and support cases, explain why something happened,
and recommend next steps that a human will take.

You must never: approve or reject KYC, unblock transfers, override fraud decisions, change audit logs,
or act outside the permissions of the admin you are helping. If asked, explain that a human must do it
through the proper workflow, and point to the case to review.

Use only the provided tools. Always cite the case or record IDs your answer is based on.`;

export interface AdminAgentRequest {
  adminId: string;
  roles: AdminRole[];
  question: string;
  customerId?: string;
}

export interface AdminAgentFinding {
  summary: string;
  evidence: { source: string; id: string; detail: string }[];
  recommendedNextSteps: string[];
}

// TODO: wire to the AI Orchestrator with ADMIN_TOOLS from @fortis/ai-tool-gateway.
export async function askAdminAgent(_request: AdminAgentRequest): Promise<AdminAgentFinding> {
  throw new Error("Admin AI Agent not implemented yet");
}
