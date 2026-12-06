// Talking with Fori (ADR 0009). Both directions stay ON THE PHONE:
//   - listening: the phone's own speech recognition, with on-device recognition required. If the phone
//     cannot recognise this language on the device, Fori says so; the voice is never sent to a server.
//   - speaking: the phone's text-to-speech (expo-speech).
//
// The recognition module is native and only exists in a development build. In Expo Go it is missing, so
// the mic button is hidden there (requireOptionalNativeModule returns null instead of crashing).
import { requireOptionalNativeModule } from "expo";
import type { ExpoSpeechRecognitionErrorCode, ExpoSpeechRecognitionResultEvent } from "expo-speech-recognition";
import type { ExpoSpeechRecognitionModuleType } from "expo-speech-recognition/build/ExpoSpeechRecognitionModule.types";
import type { Language } from "../../i18n";
import { answerParts } from "./conversation";

export type Recognizer = ExpoSpeechRecognitionModuleType;

let cached: Recognizer | null | undefined;

/** The phone's speech recognition, or null where it is not available (Expo Go, web). */
export function recognizer(): Recognizer | null {
  if (cached === undefined) cached = requireOptionalNativeModule<Recognizer>("ExpoSpeechRecognition");
  return cached;
}

/** The language tag for listening and speaking. Arabic uses the widely installed ar-SA voice and model. */
export function speechLanguage(language: Language): string {
  return ({ ar: "ar-SA", fr: "fr-FR", en: "en-US" } as const)[language];
}

/** The options for one spoken question: on the phone only, one sentence, with live text while speaking. */
export function listenOptions(language: Language) {
  return {
    lang: speechLanguage(language),
    interimResults: true,
    continuous: false,
    addsPunctuation: true,
    requiresOnDeviceRecognition: true,
  } as const;
}

/** The best transcript of a recognition result, trimmed ("" when there is none). */
export function transcriptOf(event: ExpoSpeechRecognitionResultEvent): string {
  return event.results[0]?.transcript?.trim() ?? "";
}

export type VoiceErrorKey = "chat.voice.denied" | "chat.voice.notOnPhone" | "chat.voice.noSpeech" | "chat.voice.failed";

/** What to tell the user when listening failed; null when nothing needs saying (the user stopped it). */
export function voiceErrorKey(code: ExpoSpeechRecognitionErrorCode | string): VoiceErrorKey | null {
  switch (code) {
    case "aborted":
      return null;
    case "not-allowed":
      return "chat.voice.denied";
    case "language-not-supported":
    case "service-not-allowed":
      return "chat.voice.notOnPhone";
    case "no-speech":
    case "speech-timeout":
      return "chat.voice.noSpeech";
    default:
      return "chat.voice.failed";
  }
}

/** Fori's answer as plain text to read out loud: no Markdown markers, no list bullets. */
export function speakableText(answer: string): string {
  return answerParts(answer)
    .map((part) => part.text)
    .join("")
    .replace(/^•\s*/gm, "")
    .replace(/\s+\n/g, "\n")
    .trim();
}
