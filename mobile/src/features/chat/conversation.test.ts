import { describe, expect, it } from "vitest";
import { ApiError } from "../../api/client";
import {
  MAX_MESSAGE_LENGTH, answerParts, canSend, chatErrorKey, chatReducer, foriPose, initialChat, itemsFromHistory, toolLabels,
  type ChatReply, type ChatState,
} from "./conversation";
import type { ApiChatAction, ApiChatHistory } from "@fortis/contracts";

const reply = (over: Partial<ChatReply> = {}): ChatReply => ({
  sessionId: "session-1", messageId: "m-1", answer: "You pay 59.99 MAD per month.", toolsUsed: ["get_subscriptions"],
  fallback: false, ...over,
});

describe("chat with Fori", () => {
  it("keeps the usage tool provenance on an answer", () => {
    expect(toolLabels(["get_usage_summary"])).toEqual(["chat.tools.usage"]);
  });
  it("adds the question, waits, then shows the answer with the facts it used", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q-1", text: "  How much for Spotify?  " });
    expect(asked.pending).toBe(true);
    expect(asked.items).toEqual([{ id: "q-1", role: "user", text: "How much for Spotify?" }]);
    expect(foriPose(asked)).toBe("read");

    const answered = chatReducer(asked, { type: "reply", reply: reply() });
    expect(answered.pending).toBe(false);
    expect(answered.sessionId).toBe("session-1");
    expect(answered.items.at(-1)).toEqual({
      id: "m-1", role: "fori", text: "You pay 59.99 MAD per month.", tools: ["chat.tools.subscriptions"], actions: [],
    });
    expect(foriPose(answered)).toBe("point");
  });

  it("keeps the session for follow-up questions", () => {
    const first = chatReducer(chatReducer(initialChat, { type: "send", id: "q-1", text: "a" }), { type: "reply", reply: reply() });
    const second = chatReducer(first, { type: "send", id: "q-2", text: "b" });
    expect(second.sessionId).toBe("session-1");
  });

  it("asks one question at a time", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q-1", text: "a" });
    expect(chatReducer(asked, { type: "send", id: "q-2", text: "b" })).toBe(asked);
    expect(canSend("b", true)).toBe(false);
  });

  it("never shows a fallback answer as if it were real", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q-1", text: "a" });
    for (const r of [reply({ fallback: true }), reply({ answer: "   " })]) {
      const state = chatReducer(asked, { type: "reply", reply: r });
      expect(state.items.at(-1)).toMatchObject({ role: "fori", text: null });
      expect(foriPose(state)).toBe("wait");
    }
  });

  it("shows an error and lets the user ask again", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q-1", text: "a" });
    const failed = chatReducer(asked, { type: "fail", id: "e-1", key: "chat.errorOffline" });
    expect(failed.pending).toBe(false);
    expect(failed.items.at(-1)).toEqual({ id: "e-1", role: "error", key: "chat.errorOffline" });
    expect(foriPose(failed)).toBe("wait");
    expect(canSend("again", failed.pending)).toBe(true);
  });

  it("only sends questions the backend accepts", () => {
    expect(canSend("   ", false)).toBe(false);
    expect(canSend("x".repeat(MAX_MESSAGE_LENGTH), false)).toBe(true);
    expect(canSend("x".repeat(MAX_MESSAGE_LENGTH + 1), false)).toBe(false);
  });

  it("names each known fact once and hides unknown tools", () => {
    expect(toolLabels(["get_subscriptions", "get_renewal_candidates", "get_subscriptions", "delete_everything"]))
      .toEqual(["chat.tools.subscriptions", "chat.tools.renewals"]);
  });

  it("maps failures to messages the user can act on", () => {
    expect(chatErrorKey(new ApiError("SERVER", 429))).toBe("chat.errorRateLimited");
    expect(chatErrorKey(new ApiError("OFFLINE", 0))).toBe("chat.errorOffline");
    expect(chatErrorKey(new ApiError("UNAUTHORIZED", 401))).toBe("chat.errorSignedOut");
    expect(chatErrorKey(new ApiError("NOT_SIGNED_IN", 0))).toBe("chat.errorSignedOut");
    expect(chatErrorKey(new ApiError("SERVER", 503))).toBe("chat.errorGeneric");
    expect(chatErrorKey(new Error("boom"))).toBe("chat.errorGeneric");
  });

  it("waves hello before the first question", () => {
    expect(foriPose(initialChat)).toBe("wave");
  });

  it("shows the assistant's **bold** as bold, without printing Markdown markers", () => {
    expect(answerParts("You pay **333.98 MAD** per month.")).toEqual([
      { text: "You pay ", bold: false }, { text: "333.98 MAD", bold: true }, { text: " per month.", bold: false },
    ]);
    expect(answerParts("## Renewals\n- Spotify *today*\n- `Netflix`")).toEqual([
      { text: "Renewals\n• Spotify today\n• Netflix", bold: false },
    ]);
    expect(answerParts("plain")).toEqual([{ text: "plain", bold: false }]);
  });
});


const PRICE: ApiChatAction = { type: "CHECK_OFFICIAL_PRICE", subscriptionId: "sub-1", label: "Netflix", count: null };
const REVIEW: ApiChatAction = { type: "REVIEW_DISCOVERIES", subscriptionId: null, label: null, count: 2 };

const HISTORY: ApiChatHistory = {
  sessionId: "session-9",
  retentionUntil: "2027-01-05T10:00:00Z",
  messages: [
    { id: "u1", role: "USER", text: "What do I pay?", toolsUsed: [], fallback: false, createdAt: "2026-12-06T10:00:00Z" },
    { id: "a1", role: "ASSISTANT", text: "You pay **333.98 MAD** a month.", toolsUsed: ["get_financial_summary"], fallback: false, createdAt: "2026-12-06T10:00:02Z" },
    { id: "u2", role: "USER", text: "And Netflix?", toolsUsed: [], fallback: false, createdAt: "2026-12-06T10:01:00Z" },
    { id: "a2", role: "ASSISTANT", text: "Sorry, I can't answer that right now.", toolsUsed: [], fallback: true, createdAt: "2026-12-06T10:01:02Z" },
  ],
};

const loaded = (state: ChatState = initialChat) => chatReducer(state, { type: "load", history: HISTORY });

describe("the conversation is kept (ADR 0009)", () => {
  it("shows the saved conversation again and continues its session", () => {
    const state = loaded();
    expect(state.loaded).toBe(true);
    expect(state.sessionId).toBe("session-9");
    expect(state.items.map((i) => i.role)).toEqual(["user", "fori", "user", "fori"]);
    expect(state.items[1]).toEqual({ id: "a1", role: "fori", text: "You pay **333.98 MAD** a month.", tools: ["chat.tools.spending"], actions: [] });
    expect(state.items[3]).toMatchObject({ role: "fori", text: null }); // a fallback shows the localized text
    expect(chatReducer(state, { type: "send", id: "q", text: "more" }).items.at(-1)).toMatchObject({ role: "user", text: "more" });
  });

  it("an empty history is an empty chat; a failed load says so and still lets the user ask", () => {
    const none = chatReducer(initialChat, { type: "load", history: { sessionId: null, retentionUntil: null, messages: [] } });
    expect(none).toMatchObject({ loaded: true, items: [], sessionId: undefined });
    expect(foriPose(none)).toBe("wave");

    const failed = chatReducer(initialChat, { type: "loadFailed", id: "e" });
    expect(failed.items).toEqual([{ id: "e", role: "error", key: "chat.errorHistory" }]);
    expect(canSend("hello", failed.pending || failed.working)).toBe(true);
  });

  it("never drops a question asked while the history was still loading", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q", text: "quick question" });
    const state = loaded(asked);
    expect(state.items).toEqual([{ id: "q", role: "user", text: "quick question" }]);
    expect(state.pending).toBe(true);
  });

  it("New chat starts empty", () => {
    expect(chatReducer(loaded(), { type: "reset" })).toEqual({ ...initialChat, loaded: true });
  });

  it("old answers come back without buttons: they may be out of date", () => {
    expect(itemsFromHistory(HISTORY).every((i) => i.role !== "fori" || i.actions.length === 0)).toBe(true);
  });
});

describe("Fori connects the other agents (ADR 0009)", () => {
  const answered = () => chatReducer(chatReducer(initialChat, { type: "send", id: "q", text: "Is Netflix the official price?" }),
    { type: "reply", reply: reply({ messageId: "m-7", toolsUsed: ["research_plan_options"], actions: [PRICE, REVIEW] }) });

  it("shows the buttons under the answer and the facts it used", () => {
    expect(answered().items.at(-1)).toMatchObject({ role: "fori", actions: [PRICE, REVIEW], tools: ["chat.tools.prices"] });
  });

  it("a fallback never shows buttons", () => {
    const state = chatReducer(chatReducer(initialChat, { type: "send", id: "q", text: "a" }),
      { type: "reply", reply: reply({ fallback: true, actions: [PRICE] }) });
    expect(state.items.at(-1)).toMatchObject({ text: null, actions: [] });
  });

  it("a used button disappears, so a price check is never started twice", () => {
    const state = chatReducer(answered(), { type: "useAction", messageId: "m-7", action: PRICE });
    expect(state.items.at(-1)).toMatchObject({ actions: [REVIEW] });
  });

  it("while an agent works, Fori reads and no question can be sent; then the line shows the result", () => {
    const working = chatReducer(answered(), { type: "workStart", id: "w-1", provider: "Netflix" });
    expect(working.working).toBe(true);
    expect(working.items.at(-1)).toEqual({ id: "w-1", role: "work", provider: "Netflix", state: "working" });
    expect(foriPose(working)).toBe("read");
    expect(canSend("hello", working.pending || working.working)).toBe(false);
    expect(chatReducer(working, { type: "send", id: "q2", text: "hello" })).toBe(working);
    expect(chatReducer(working, { type: "workStart", id: "w-2", provider: "Deezer" })).toBe(working); // one at a time

    const done = chatReducer(working, { type: "workEnd", id: "w-1", state: "done" });
    expect(done.working).toBe(false);
    expect(done.items.at(-1)).toMatchObject({ role: "work", state: "done" });
    expect(foriPose(chatReducer(working, { type: "workEnd", id: "w-1", state: "rateLimited" }))).toBe("wait");
  });

  it("names the new facts Fori can use", () => {
    expect(toolLabels(["get_pending_discoveries", "get_agent_activity", "research_plan_options"]))
      .toEqual(["chat.tools.discoveries", "chat.tools.activity", "chat.tools.prices"]);
  });
});

describe("answer text", () => {
  it("keeps the line break between a bold heading and its list (seen live: \"Totals• Monthly\")", () => {
    const parts = answerParts("- **Totals**  \n  - Monthly: 442.23 MAD  \n  - Yearly: 5306.76 MAD");
    expect(parts.map((p) => p.text).join("")).toBe("• Totals\n• Monthly: 442.23 MAD\n• Yearly: 5306.76 MAD");
    expect(parts[1]).toEqual({ text: "Totals", bold: true });
  });
});

describe("after a voice call (ADR 0010)", () => {
  it("shows the backend's conversation, with the spoken questions and answers, instead of the old screen", () => {
    const before = chatReducer(initialChat, { type: "send", id: "q", text: "typed before the call" });
    const answered = chatReducer(before, {
      type: "reply",
      reply: { sessionId: "session-1", messageId: "m1", answer: "Hi", toolsUsed: [], fallback: false, actions: [] },
    });
    const withNotice = chatReducer(answered, { type: "notice", id: "e", key: "chat.call.failed" });

    const after = chatReducer(withNotice, { type: "reload", history: HISTORY });
    expect(after.sessionId).toBe("session-9");
    expect(after.items.map((i) => i.id)).toEqual(HISTORY.messages.map((m) => m.id));
  });

  it("does not replace the chat while a typed question is still waiting for its answer", () => {
    const waiting = chatReducer(initialChat, { type: "send", id: "q", text: "still waiting" });
    expect(chatReducer(waiting, { type: "reload", history: HISTORY })).toBe(waiting);
  });
});
