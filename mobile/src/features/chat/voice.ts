// Talking with Fori in a Vapi voice call (ADR 0010; it replaces ADR 0009's on-device voice).
//
// Vapi turns the user's speech into text and Fori's answers into speech. The answers come from the Fortis
// backend, through the same chat as typed questions. So during a call the user's VOICE goes to Vapi and its
// speech providers. The app therefore asks for the VOICE / CHAT consent before the first call, and the
// backend checks it again on every call.
//
// The Vapi SDK runs on Daily's native WebRTC, which exists only in a development build. In Expo Go those
// native modules are missing; importing the SDK there would crash, so it is loaded lazily and only when they
// exist, and the call button is hidden otherwise.
import type { ApiConsentList, ApiConsentRequest } from "@fortis/contracts";
import { NativeModules } from "react-native";
import { ApiError } from "../../api/client";
import type { Language } from "../../i18n";

/** Public by design (a Vapi public key can only start calls with stored assistants' rules). */
export const VAPI_PUBLIC_KEY = process.env.EXPO_PUBLIC_VAPI_PUBLIC_KEY?.trim() ?? "";
export const VAPI_ASSISTANT_ID = process.env.EXPO_PUBLIC_VAPI_ASSISTANT_ID?.trim() ?? "";

/** The consent text version the app shows (chat.call.consentBody), as on the backend (consent-v1-draft). */
export const VOICE_CONSENT_POLICY_VERSION = "consent-v1-draft";

/** Exactly what the consent screen agrees to: the voice, for chatting with Fori, through Vapi. */
export const VOICE_CONSENT: ApiConsentRequest = {
  sourceType: "VOICE",
  purpose: "CHAT",
  scope: { processor: "VAPI" },
  policyVersion: VOICE_CONSENT_POLICY_VERSION,
};

export function hasVoiceConsent(list: ApiConsentList): boolean {
  return list.consents.some((c) => c.active && c.sourceType === "VOICE" && c.purpose === "CHAT");
}

type Modules = Record<string, unknown>;

/** True when Daily's native modules are in this build (a dev build; not Expo Go, not web). */
export function voiceNativeAvailable(modules: Modules = NativeModules): boolean {
  return modules.DailyNativeUtils != null && modules.WebRTCModule != null;
}

/** The call button shows only when the app has Vapi's ids and the native modules. */
export function voiceAvailable(modules: Modules = NativeModules, publicKey = VAPI_PUBLIC_KEY, assistantId = VAPI_ASSISTANT_ID): boolean {
  return publicKey !== "" && assistantId !== "" && voiceNativeAvailable(modules);
}

/** Deepgram nova-3 language codes for the app's languages. */
export function transcriberLanguage(language: Language): "en" | "fr" | "ar" {
  return language;
}

/**
 * What the app changes on the stored "Fori" assistant for one call:
 *   - the one-call token, so the backend knows whose call this is (sent back on every question);
 *   - the user's language, for hearing and for Fori's first words.
 * The model URL cannot be changed from the app (Vapi refuses it with a public key).
 */
export function callOverrides(voiceToken: string, language: Language, firstMessage: string) {
  return {
    metadata: { fortisVoiceToken: voiceToken },
    firstMessage,
    transcriber: { provider: "deepgram" as const, model: "nova-3" as const, language: transcriberLanguage(language) },
  };
}

export type CallErrorKey =
  | "chat.call.consentNeeded" | "chat.call.unavailable" | "chat.call.rateLimited" | "chat.call.micDenied" | "chat.call.failed";

/** What to tell the user when a call could not start or broke. */
export function callErrorKey(error: unknown): CallErrorKey {
  if (error instanceof ApiError) {
    if (error.status === 403) return "chat.call.consentNeeded";
    if (error.status === 503) return "chat.call.unavailable";
    if (error.status === 429) return "chat.call.rateLimited";
    return "chat.call.failed";
  }
  const text = describe(error).toLowerCase();
  if (text.includes("permission") || text.includes("notallowed") || text.includes("not allowed")) return "chat.call.micDenied";
  return "chat.call.failed";
}

/** An SDK error as text, nested parts included (Daily wraps its errors: { error: { msg } }). */
function describe(error: unknown): string {
  if (error instanceof Error) return `${error.name} ${error.message}`;
  try {
    return JSON.stringify(error) ?? String(error);
  } catch {
    return String(error);
  }
}

/** The parts of the Vapi SDK the chat uses. */
export interface VoiceClient {
  start(assistantId: string, overrides: ReturnType<typeof callOverrides>): Promise<unknown>;
  stop(): Promise<void> | void;
  setMuted?(muted: boolean): void;
  on(event: "message", listener: (message: { type?: string; transcript?: string }) => void): unknown;
  on(event: "call-start" | "call-end" | "speech-start" | "speech-end", listener: () => void): unknown;
  on(event: "error", listener: (error: unknown) => void): unknown;
  removeAllListeners(): unknown;
}

/** A Vapi client, or null where voice is not available. Loads the SDK only then (see the top of this file). */
export function createVoiceClient(): VoiceClient | null {
  if (!voiceAvailable()) return null;
  // Daily needs crypto.getRandomValues before it loads.
  // eslint-disable-next-line @typescript-eslint/no-require-imports -- loaded lazily: importing it in Expo Go crashes
  require("react-native-get-random-values");
  // eslint-disable-next-line @typescript-eslint/no-require-imports -- loaded lazily: importing it in Expo Go crashes
  const Vapi = require("@vapi-ai/react-native").default as new (key: string) => VoiceClient;
  return new Vapi(VAPI_PUBLIC_KEY);
}

/** Serialize SDK starts: stopping before its HTTP request returns does not reset Vapi's started flag. */
export class VoiceStartGate {
  private generation = 0;
  private pending: number | null = null;
  begin(): number | null {
    if (this.pending !== null) return null;
    const attempt = ++this.generation;
    this.pending = attempt;
    return attempt;
  }
  cancel(): void { this.generation++; }
  isCurrent(attempt: number): boolean { return this.generation === attempt; }
  finish(attempt: number): void { if (this.pending === attempt) this.pending = null; }
}
