// The chat with Fori (ARCHITECTURE.md §8.5, §12 item 11). Pure state, no React: the screen renders it.
//
// The conversation lives only on this screen. The backend keeps the session (and its retention rules);
// the app keeps the sessionId so follow-up questions continue the same conversation.
import { ApiError } from "../../api/client";

/** Same limit as the backend (POST /v1/chat/messages: message 1..2000 characters). */
export const MAX_MESSAGE_LENGTH = 2000;

/** The read-only Fortis facts the assistant may use (backend ChatTools); unknown names are not shown. */
const TOOL_LABELS: Record<string, string> = {
  get_subscriptions: "chat.tools.subscriptions",
  get_renewal_candidates: "chat.tools.renewals",
  get_value_assessment: "chat.tools.value",
  get_recommendations: "chat.tools.recommendations",
  get_financial_summary: "chat.tools.spending",
};

export type ChatErrorKey = "chat.errorRateLimited" | "chat.errorOffline" | "chat.errorSignedOut" | "chat.errorGeneric";

export type ChatItem =
  | { id: string; role: "user"; text: string }
  /** `text` is null when the assistant could not answer (fallback): show "chat.fallback" instead. */
  | { id: string; role: "fori"; text: string | null; tools: string[] }
  | { id: string; role: "error"; key: ChatErrorKey };

export interface ChatState {
  items: ChatItem[];
  sessionId?: string;
  pending: boolean;
}

export const initialChat: ChatState = { items: [], pending: false };

export interface ChatReply {
  sessionId: string;
  messageId: string;
  answer: string;
  toolsUsed: string[];
  fallback: boolean;
}

export type ChatAction =
  | { type: "send"; id: string; text: string }
  | { type: "reply"; reply: ChatReply }
  | { type: "fail"; id: string; key: ChatErrorKey };

export function chatReducer(state: ChatState, action: ChatAction): ChatState {
  switch (action.type) {
    case "send":
      if (state.pending) return state; // one question at a time
      return { ...state, pending: true, items: [...state.items, { id: action.id, role: "user", text: action.text.trim() }] };
    case "reply": {
      const { reply } = action;
      const answer = reply.answer.trim();
      const text = reply.fallback || !answer ? null : answer;
      return {
        sessionId: reply.sessionId,
        pending: false,
        items: [...state.items, { id: reply.messageId, role: "fori", text, tools: toolLabels(reply.toolsUsed) }],
      };
    }
    case "fail":
      return { ...state, pending: false, items: [...state.items, { id: action.id, role: "error", key: action.key }] };
  }
}

/** A question can be sent when it has text, fits the backend limit and no answer is pending. */
export function canSend(text: string, pending: boolean): boolean {
  const trimmed = text.trim();
  return !pending && trimmed.length > 0 && trimmed.length <= MAX_MESSAGE_LENGTH;
}

/** The i18n keys of the facts an answer used, once each, in the order the assistant used them. */
export function toolLabels(tools: readonly string[]): string[] {
  const labels: string[] = [];
  for (const tool of tools) {
    const label = TOOL_LABELS[tool];
    if (label && !labels.includes(label)) labels.push(label);
  }
  return labels;
}

/** What to tell the user when a question could not be sent or answered. */
export function chatErrorKey(error: unknown): ChatErrorKey {
  if (!(error instanceof ApiError)) return "chat.errorGeneric";
  if (error.status === 429) return "chat.errorRateLimited";
  if (error.kind === "OFFLINE") return "chat.errorOffline";
  if (error.kind === "NOT_SIGNED_IN" || error.kind === "UNAUTHORIZED") return "chat.errorSignedOut";
  return "chat.errorGeneric";
}

/** Fori's pose for the conversation's current moment. */
export function foriPose(state: ChatState): "wave" | "read" | "point" | "wait" {
  if (state.pending) return "read";
  const last = state.items.at(-1);
  if (!last) return "wave";
  if (last.role === "error" || (last.role === "fori" && last.text === null)) return "wait";
  return "point";
}

/**
 * The assistant writes light Markdown. Show **bold** as bold, list dashes as •, and drop the other markers
 * (`*`, `#`, backticks) instead of printing them. Underscores stay: they can be part of a name.
 */
export function answerParts(text: string): { text: string; bold: boolean }[] {
  const parts: { text: string; bold: boolean }[] = [];
  const clean = (s: string) => s.replace(/^#{1,6}\s+/gm, "").replace(/^\s*[-*]\s+/gm, "• ").replace(/`|\*(?!\*)/g, "");
  text.split(/\*\*(.+?)\*\*/gs).forEach((piece, i) => {
    const value = clean(piece);
    if (value) parts.push({ text: value, bold: i % 2 === 1 });
  });
  return parts;
}
