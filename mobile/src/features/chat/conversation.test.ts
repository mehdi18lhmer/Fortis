import { describe, expect, it } from "vitest";
import { ApiError } from "../../api/client";
import {
  MAX_MESSAGE_LENGTH, answerParts, canSend, chatErrorKey, chatReducer, foriPose, initialChat, toolLabels, type ChatReply,
} from "./conversation";

const reply = (over: Partial<ChatReply> = {}): ChatReply => ({
  sessionId: "session-1", messageId: "m-1", answer: "You pay 59.99 MAD per month.", toolsUsed: ["get_subscriptions"],
  fallback: false, ...over,
});

describe("chat with Fori", () => {
  it("adds the question, waits, then shows the answer with the facts it used", () => {
    const asked = chatReducer(initialChat, { type: "send", id: "q-1", text: "  How much for Spotify?  " });
    expect(asked.pending).toBe(true);
    expect(asked.items).toEqual([{ id: "q-1", role: "user", text: "How much for Spotify?" }]);
    expect(foriPose(asked)).toBe("read");

    const answered = chatReducer(asked, { type: "reply", reply: reply() });
    expect(answered.pending).toBe(false);
    expect(answered.sessionId).toBe("session-1");
    expect(answered.items.at(-1)).toEqual({
      id: "m-1", role: "fori", text: "You pay 59.99 MAD per month.", tools: ["chat.tools.subscriptions"],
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
