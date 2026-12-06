// POST /v1/chat/messages (ARCHITECTURE.md §8.5, §11.1): the backend runs the Chatbot Agent with
// read-only tools scoped to the signed-in user. The app never talks to the AI service directly.
// GET /v1/chat/sessions/latest and DELETE /v1/chat/sessions/{id} keep or end the conversation (ADR 0009).
// POST /v1/voice/calls starts a Vapi voice call with Fori (ADR 0010).
import type { ApiChatHistory, ApiChatReply, ApiChatRequest, ApiVoiceCall, ApiVoiceCallRequest } from "@fortis/contracts";
import { apiDelete, apiGet, apiSend, type ApiSession } from "../../api/client";

export const askFori = (session: ApiSession | null, body: ApiChatRequest) =>
  apiSend<ApiChatReply>(session, "POST", "/v1/chat/messages", body);

export const fetchLatestChat = (session: ApiSession | null, signal?: AbortSignal) =>
  apiGet<ApiChatHistory>(session, "/v1/chat/sessions/latest", { signal });

export const deleteChat = (session: ApiSession | null, sessionId: string) =>
  apiDelete(session, `/v1/chat/sessions/${encodeURIComponent(sessionId)}`);

export const startVoiceCall = (session: ApiSession | null, body: ApiVoiceCallRequest) =>
  apiSend<ApiVoiceCall>(session, "POST", "/v1/voice/calls", body);
