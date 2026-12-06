// POST /v1/chat/messages (ARCHITECTURE.md §8.5, §11.1): the backend runs the Chatbot Agent with
// read-only tools scoped to the signed-in user. The app never talks to the AI service directly.
import type { ApiChatReply, ApiChatRequest } from "@fortis/contracts";
import { apiSend, type ApiSession } from "../../api/client";

export const askFori = (session: ApiSession | null, body: ApiChatRequest) =>
  apiSend<ApiChatReply>(session, "POST", "/v1/chat/messages", body);
