# ADR 0010 — Talk to Fori with a Vapi voice call

**Status:** Proposed (built on 2026-12-06; awaiting the project owner's review). Replaces the voice part (section 4) of [ADR 0009](0009-fori-connected-agents-kept-chat-voice.md).

**Date:** 2026-12-06

## Context

- ADR 0009 kept voice on the phone: the phone recognised the question and read the answer.
- The project owner then asked to talk to Fori through a **Vapi** voice agent, and chose to **replace** the on-device voice with it (2026-12-06).
- Vapi is a hosted voice platform. During a call, the user's voice goes to Vapi and its speech providers:
  - speech-to-text: Deepgram;
  - text-to-speech: ElevenLabs.
- That is new personal data sent to new processors. ARCHITECTURE.md §13 and §19.1 therefore require an explicit consent before any audio leaves the phone. §20 lists CNDP review and international data transfer as open questions.
- What must not change:
  - Fori's answers come only from the user's own Fortis data, through the read-only tools and the checks of ADR 0009 (§3.5, §19.9, §19.11).
  - Fori never gets write authority (§13).
  - Spring Boot stays the only system of record (§19.3).

## Decision

### 1. Vapi does the voice; Fori, in the backend, gives the answer

Vapi is configured as a **custom LLM** assistant whose "model" is the Fortis backend:

```
Phone (Vapi SDK) ──audio──▶ Vapi ─ Deepgram (speech → text)
                              │
                              ▼  POST /v1/voice/vapi/chat/completions  (text only)
                          Spring Boot ── ChatService.ask() ── AI service (Chatbot Agent, same tools and checks)
                              │
                              ▼  the answer (text, OpenAI-style SSE)
                            Vapi ─ ElevenLabs (text → speech) ──audio──▶ Phone
```

- Every spoken question goes through **the same `ChatService.ask`** as a typed one: same tools, same user scoping, same `UNGROUNDED_TOPIC` refusal, same fallback, same 30-questions-per-hour limit, and it is saved in the same kept conversation.
- Vapi's own model, tools and prompt are not used. Vapi only turns speech into text and text into speech.
- The backend reads only the **last user message** from Vapi's request. The conversation history comes from Fortis's own `chat_messages`, never from Vapi's transcript. So Vapi (or anyone calling the endpoint) cannot inject earlier "assistant" turns.
- The answer is turned into speakable text (no `**`, no `- ` bullets).
- Vapi needs words quickly (its custom-LLM timeout), so the backend first streams a short "one moment" in the call's language, then the answer.

### 2. Who is calling: a one-call voice token

Vapi's servers call the backend, so the user's login token is not there. Two checks replace it:

1. **Vapi itself.** The request must carry `Authorization: Bearer <VAPI_CUSTOM_LLM_SECRET>`, Vapi's *custom-llm credential*, compared in constant time. With no secret configured, every voice request is refused.
   - The endpoint has its own Spring Security filter chain without the JWT resource server, so this header is not mistaken for a user's login token.
2. **The user.** Before a call, the logged-in app calls `POST /v1/voice/calls`. The backend returns a random **voice token** (256 bits) and stores only its SHA-256 hash in `voice_calls`, with the user, the conversation to continue, the language and an expiry (15 minutes). The app starts the Vapi call with `assistantOverrides.metadata.fortisVoiceToken`. Vapi sends the assistant metadata on every custom-LLM request (`metadataSendMode: "variable"`).
   - The first request ties the token to Vapi's `call.id`. A request with another call id is refused.
   - An expired, unknown or other-call token gets a fixed spoken refusal; nothing is asked or saved.

`POST /v1/voice/calls`:
- refuses without an active `VOICE` / `CHAT` consent (403 `CONSENT_REQUIRED`);
- refuses when `fortis.voice.enabled` is false (503);
- answers 404 for a conversation that is not the user's;
- answers 429 after `fortis.voice.max-calls-per-hour` (default 10).

### 3. Consent before any audio leaves the phone

- New consent source `VOICE` (migration V14), purpose `CHAT`, scope `{"processor": "VAPI"}`.
- The first time the user taps the call button, the app explains in plain words where the voice goes (Vapi, Deepgram, ElevenLabs, outside Morocco) and asks. The call starts only after the consent is stored.
- Revoking the consent (DELETE /v1/consents/{id}) stops new calls and further questions in an existing call. The backend checks consent at call creation, question preparation, before starting an answer, and after generation before returning private answer text. A missing or malformed Vapi call ID is refused before token binding.

### 4. What Vapi keeps

The assistant is created by `infra/vapi/setup-assistant.mjs` with:
- `artifactPlan.recordingEnabled: false`, so no recording;
- `maxDurationSeconds: 600`;
- background denoising on.

Vapi still keeps call logs and transcripts by default. The owner should also turn on **Zero Data Retention** in the Vapi dashboard (organization-wide; it is not an API field). Until then, transcripts are kept by Vapi.

### 5. The on-device voice is removed

- `expo-speech-recognition` and `expo-speech` are removed, as the owner chose.
- The chat's mic and speaker buttons become one **call** button.
- During a call, the screen shows "Talking with Fori" and an End button. When the call ends, the chat reloads the conversation, so the spoken questions and answers appear as text.
- The Vapi SDK needs native WebRTC (Daily). It exists only in a **development build**. In Expo Go the call button is hidden, and typing still works.

## Consequences

- New processors (Vapi, Deepgram, ElevenLabs) receive the user's voice and the text of questions and answers, which can include subscription names and amounts. This needs:
  - CNDP review and a data-processing agreement with Vapi before real users (§20);
  - the consent text (`consent-v1-draft`) to be reviewed.
- Voice works only with a public HTTPS backend URL, which Vapi requires. Local testing needs a tunnel (for example `cloudflared tunnel --url http://localhost:8080`).
- Package versions: the app pins `@vapi-ai/react-native` 0.3.0, `@daily-co/react-native-daily-js` 0.88.0, `@daily-co/react-native-webrtc` 124.0.6-daily.2, and the Daily config plugin 0.0.13. Peer-dependency rules allow these explicit Daily versions with Vapi's older declarations. JavaScript exports pass, but native compatibility and audio still need a real call on a development build.
- Secrets:
  - `VAPI_PRIVATE_KEY`: only for the setup script, never in the app.
  - `VAPI_CUSTOM_LLM_SECRET`: backend and Vapi only.
  - `EXPO_PUBLIC_VAPI_PUBLIC_KEY` and `EXPO_PUBLIC_VAPI_ASSISTANT_ID`: public by design.

## Tests

- Backend `VoiceIntegrationTest` (real PostgreSQL):
  - A call needs consent, the flag, and the user's own conversation; the hourly limit applies.
  - The Vapi endpoint refuses without or with a wrong secret, and refuses an unknown, expired or other-call token.
  - A spoken question is answered by the same chat, saved in the same conversation, and the answer comes back as SSE with `[DONE]`.
  - Only the last user message is used: an injected earlier assistant turn is ignored.
  - Revoking the consent stops new calls and further questions; revocation between preparation and answer is checked.
  - Concurrent call starts cannot exceed the hourly limit.
- Mobile:
  - Voice helpers: the Vapi call options (token in metadata, language, first message), the consent terms, errors.
  - The call button is hidden when the native module is missing.
