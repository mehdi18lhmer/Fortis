import { describe, expect, it, vi } from "vitest";
import { listenOptions, recognizer, speakableText, speechLanguage, transcriptOf, voiceErrorKey } from "./voice";

// Hoisted by vitest above the imports: as in Expo Go, the phone's recognition module is missing.
vi.mock("expo", () => ({ requireOptionalNativeModule: vi.fn(() => null) }));

describe("talking with Fori (ADR 0009)", () => {
  it("has no microphone where the phone's recognition is missing (Expo Go): no crash, just no mic", () => {
    expect(recognizer()).toBeNull();
  });

  it("listens on the phone only, in the app's language", () => {
    expect(listenOptions("fr")).toMatchObject({ lang: "fr-FR", requiresOnDeviceRecognition: true, continuous: false });
    expect(speechLanguage("ar")).toBe("ar-SA");
    expect(speechLanguage("en")).toBe("en-US");
  });

  it("takes the best transcript", () => {
    expect(transcriptOf({ isFinal: true, results: [{ transcript: "  how much for netflix ", confidence: 0.9, segments: [] }] }))
      .toBe("how much for netflix");
    expect(transcriptOf({ isFinal: false, results: [] })).toBe("");
  });

  it("explains failures in plain words, and says nothing when the user stopped", () => {
    expect(voiceErrorKey("aborted")).toBeNull();
    expect(voiceErrorKey("not-allowed")).toBe("chat.voice.denied");
    expect(voiceErrorKey("language-not-supported")).toBe("chat.voice.notOnPhone");
    expect(voiceErrorKey("service-not-allowed")).toBe("chat.voice.notOnPhone");
    expect(voiceErrorKey("no-speech")).toBe("chat.voice.noSpeech");
    expect(voiceErrorKey("network")).toBe("chat.voice.failed");
  });

  it("reads the answer without Markdown or bullets", () => {
    expect(speakableText("You pay **99.00 MAD**.\n- Spotify\n- `Netflix`")).toBe("You pay 99.00 MAD.\nSpotify\nNetflix");
  });
});
