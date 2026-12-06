import { describe, expect, it, vi } from "vitest";
import { ApiError } from "../../api/client";
import {
  VoiceStartGate, VOICE_CONSENT, callErrorKey, callOverrides, createVoiceClient, hasVoiceConsent, transcriberLanguage, voiceAvailable, voiceNativeAvailable,
} from "./voice";

// Hoisted by vitest above the imports: as in Expo Go, Daily's native modules are missing.
vi.mock("react-native", () => ({ NativeModules: {} }));

const native = { DailyNativeUtils: {}, WebRTCModule: {} };
const consent = (sourceType: string, purpose: string, active: boolean) => ({
  id: "c", sourceType, purpose, active, scope: {}, policyVersion: "consent-v1-draft", grantedAt: "2026-12-06T00:00:00Z", revokedAt: null,
}) as never;

describe("talking with Fori in a Vapi call (ADR 0010)", () => {
  it("has no call button where Daily's native modules are missing (Expo Go): no SDK import, no crash", () => {
    expect(voiceNativeAvailable({})).toBe(false);
    expect(voiceNativeAvailable({ DailyNativeUtils: {} })).toBe(false);
    expect(voiceNativeAvailable(native)).toBe(true);
    expect(createVoiceClient()).toBeNull();
  });

  it("needs Vapi's public key and assistant id as well as the native modules", () => {
    expect(voiceAvailable(native, "pk", "asst")).toBe(true);
    expect(voiceAvailable(native, "", "asst")).toBe(false);
    expect(voiceAvailable(native, "pk", "")).toBe(false);
    expect(voiceAvailable({}, "pk", "asst")).toBe(false);
  });

  it("asks for exactly the voice consent the backend checks: VOICE for CHAT, through Vapi", () => {
    expect(VOICE_CONSENT).toEqual({
      sourceType: "VOICE", purpose: "CHAT", scope: { processor: "VAPI" }, policyVersion: "consent-v1-draft",
    });
    const list = (consents: never[]) => ({ policyVersion: "consent-v1-draft", consents });
    expect(hasVoiceConsent(list([consent("VOICE", "CHAT", true)]))).toBe(true);
    expect(hasVoiceConsent(list([consent("VOICE", "CHAT", false)]))).toBe(false);
    expect(hasVoiceConsent(list([consent("EMAIL_RECEIPT", "DISCOVERY", true)]))).toBe(false);
  });

  it("gives Vapi the one-call token in the assistant metadata, and the app's language for hearing", () => {
    expect(callOverrides("tok", "fr", "Bonjour")).toEqual({
      metadata: { fortisVoiceToken: "tok" },
      firstMessage: "Bonjour",
      transcriber: { provider: "deepgram", model: "nova-3", language: "fr" },
    });
    expect(transcriberLanguage("ar")).toBe("ar");
    // The model URL is never set from the app (Vapi refuses it with a public key; the backend is fixed).
    expect(JSON.stringify(callOverrides("tok", "en", "Hi"))).not.toContain("url");
  });

  it("tells the user why a call did not start", () => {
    expect(callErrorKey(new ApiError("FORBIDDEN" as never, 403))).toBe("chat.call.consentNeeded");
    expect(callErrorKey(new ApiError("UNAVAILABLE" as never, 503))).toBe("chat.call.unavailable");
    expect(callErrorKey(new ApiError("RATE_LIMITED" as never, 429))).toBe("chat.call.rateLimited");
    expect(callErrorKey(new ApiError("SERVER" as never, 500))).toBe("chat.call.failed");
    expect(callErrorKey({ error: { msg: "NotAllowedError: Permission denied" } })).toBe("chat.call.micDenied");
    expect(callErrorKey(new Error("Microphone permission denied"))).toBe("chat.call.micDenied");
    expect(callErrorKey({ type: "daily-error" })).toBe("chat.call.failed");
  });
});


describe("voice start serialization", () => {
  it("keeps a cancelled pending start isolated until it settles", async () => {
    const gate = new VoiceStartGate();
    const first = gate.begin();
    expect(first).not.toBeNull();
    gate.cancel();
    expect(gate.isCurrent(first!)).toBe(false);
    expect(gate.begin()).toBeNull();
    gate.finish(first!);
    const second = gate.begin();
    expect(second).not.toBeNull();
    expect(gate.isCurrent(second!)).toBe(true);
    expect(gate.isCurrent(first!)).toBe(false);
    gate.finish(first!); // stale completion cannot unlock the new start
    expect(gate.begin()).toBeNull();
    gate.finish(second!);
    expect(gate.isCurrent(second!)).toBe(true); // live events remain current after start resolves
  });
});
