// The chat with Fori (ARCHITECTURE.md §8.5, §12 item 11). Pure state, no React: the screen renders it.
//
// The backend keeps the conversation (and its retention rules); the screen loads the latest one when it
// opens (ADR 0009) and keeps the sessionId so follow-up questions continue it. "New chat" deletes it.
import type { ApiChatAction, ApiChatHistory } from "@fortis/contracts";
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
  research_plan_options: "chat.tools.prices",
  get_pending_discoveries: "chat.tools.discoveries",
  get_agent_activity: "chat.tools.activity",
  get_usage_summary: "chat.tools.usage",
};

export type ChatErrorKey =
  | "chat.errorRateLimited" | "chat.errorOffline" | "chat.errorSignedOut" | "chat.errorGeneric" | "chat.errorHistory"
  | "chat.call.consentNeeded" | "chat.call.unavailable" | "chat.call.rateLimited" | "chat.call.micDenied" | "chat.call.failed";

/** Another agent working because the user tapped a button (today: the Research Agent's price check). */
export type WorkState = "working" | "done" | "failed" | "rateLimited";

export type ChatItem =
  | { id: string; role: "user"; text: string }
  /**
   * `text` is null when the assistant could not answer (fallback): show "chat.fallback" instead.
   * `actions` are the buttons under the answer; a used button is removed, and loaded history has none.
   */
  | { id: string; role: "fori"; text: string | null; tools: string[]; actions: ApiChatAction[] }
  | { id: string; role: "work"; provider: string; state: WorkState }
  | { id: string; role: "error"; key: ChatErrorKey };

export interface ChatState {
  items: ChatItem[];
  sessionId?: string;
  /** A question is waiting for its answer. */
  pending: boolean;
  /** Another agent is working for the user (no question can be sent meanwhile). */
  working: boolean;
  /** The saved conversation has been loaded (or there was none). */
  loaded: boolean;
}

export const initialChat: ChatState = { items: [], pending: false, working: false, loaded: false };

export interface ChatReply {
  sessionId: string;
  messageId: string;
  answer: string;
  toolsUsed: string[];
  fallback: boolean;
  actions?: ApiChatAction[];
}

export type ChatAction =
  | { type: "send"; id: string; text: string }
  | { type: "reply"; reply: ChatReply }
  | { type: "fail"; id: string; key: ChatErrorKey }
  | { type: "load"; history: ApiChatHistory }
  | { type: "reload"; history: ApiChatHistory }
  | { type: "loadFailed"; id: string }
  | { type: "reset" }
  | { type: "useAction"; messageId: string; action: ApiChatAction }
  | { type: "workStart"; id: string; provider: string }
  | { type: "workEnd"; id: string; state: Exclude<WorkState, "working"> }
  | { type: "notice"; id: string; key: ChatErrorKey };

/** The saved conversation as chat items, oldest first. Old answers get no buttons: they may be out of date. */
export function itemsFromHistory(history: ApiChatHistory): ChatItem[] {
  return history.messages.map((m): ChatItem => m.role === "USER"
    ? { id: m.id, role: "user", text: m.text }
    : { id: m.id, role: "fori", text: m.fallback || !m.text.trim() ? null : m.text.trim(), tools: toolLabels(m.toolsUsed), actions: [] });
}

const sameAction = (a: ApiChatAction, b: ApiChatAction) => a.type === b.type && a.subscriptionId === b.subscriptionId;

export function chatReducer(state: ChatState, action: ChatAction): ChatState {
  switch (action.type) {
    case "send":
      if (state.pending || state.working) return state; // one question at a time
      return { ...state, pending: true, items: [...state.items, { id: action.id, role: "user", text: action.text.trim() }] };
    case "reply": {
      const { reply } = action;
      const answer = reply.answer.trim();
      const text = reply.fallback || !answer ? null : answer;
      const actions = text === null ? [] : (reply.actions ?? []);
      return {
        ...state,
        sessionId: reply.sessionId,
        pending: false,
        items: [...state.items, { id: reply.messageId, role: "fori", text, tools: toolLabels(reply.toolsUsed), actions }],
      };
    }
    case "fail":
      return { ...state, pending: false, items: [...state.items, { id: action.id, role: "error", key: action.key }] };
    case "notice":
      return { ...state, items: [...state.items, { id: action.id, role: "error", key: action.key }] };
    case "load":
      // A question asked while the history was loading wins: never drop what the user just typed.
      if (state.items.length > 0) return { ...state, loaded: true };
      return { ...state, loaded: true, sessionId: action.history.sessionId ?? undefined, items: itemsFromHistory(action.history) };
    case "reload":
      // After a voice call: the backend kept the spoken questions and answers; show its conversation as it is.
      if (state.pending) return state;
      return { ...state, loaded: true, sessionId: action.history.sessionId ?? undefined, items: itemsFromHistory(action.history) };
    case "loadFailed":
      return { ...state, loaded: true, items: [...state.items, { id: action.id, role: "error", key: "chat.errorHistory" }] };
    case "reset":
      return { ...initialChat, loaded: true };
    case "useAction":
      return {
        ...state,
        items: state.items.map((item) => item.role === "fori" && item.id === action.messageId
          ? { ...item, actions: item.actions.filter((a) => !sameAction(a, action.action)) }
          : item),
      };
    case "workStart":
      if (state.working || state.pending) return state;
      return { ...state, working: true, items: [...state.items, { id: action.id, role: "work", provider: action.provider, state: "working" }] };
    case "workEnd":
      return {
        ...state,
        working: false,
        items: state.items.map((item) => item.role === "work" && item.id === action.id ? { ...item, state: action.state } : item),
      };
  }
}

/** A question can be sent when it has text, fits the backend limit, and nothing is pending (`busy`). */
export function canSend(text: string, busy: boolean): boolean {
  const trimmed = text.trim();
  return !busy && trimmed.length > 0 && trimmed.length <= MAX_MESSAGE_LENGTH;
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
  if (state.pending || state.working) return "read";
  const last = state.items.at(-1);
  if (!last) return "wave";
  if (last.role === "error" || (last.role === "fori" && last.text === null)) return "wait";
  if (last.role === "work" && last.state !== "done") return "wait";
  return "point";
}

/**
 * The assistant writes light Markdown. Show **bold** as bold, list dashes as •, and drop the other markers
 * (`*`, `#`, backticks) instead of printing them. Underscores stay: they can be part of a name.
 */
export function answerParts(text: string): { text: string; bold: boolean }[] {
  const parts: { text: string; bold: boolean }[] = [];
  // [ \t] and not \s: a line break before a list line must stay (it separates "**Totals**" from "• Monthly").
  const clean = (s: string) => s.replace(/^#{1,6}[ \t]+/gm, "").replace(/^[ \t]*[-*][ \t]+/gm, "• ").replace(/[ \t]+\n/g, "\n").replace(/`|\*(?!\*)/g, "");
  text.split(/\*\*(.+?)\*\*/gs).forEach((piece, i) => {
    const value = clean(piece);
    if (value) parts.push({ text: value, bold: i % 2 === 1 });
  });
  return parts;
}
