package com.fortis.chat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * GET /v1/chat/sessions/latest (ADR 0009): the conversation the app shows again when the chat opens.
 *
 * @param sessionId      send it with the next question to continue; null when there is no conversation
 * @param retentionUntil when Fortis deletes it (fortis.chat.retention after the last message); null if none
 * @param messages       the last {@link ChatService#SHOWN_MESSAGES} questions and answers, oldest first
 */
public record ChatHistory(UUID sessionId, Instant retentionUntil, List<Message> messages) {

    static final ChatHistory NONE = new ChatHistory(null, null, List.of());

    /**
     * @param role      USER or ASSISTANT
     * @param text      the question, or the answer (Fortis's fixed fallback text when `fallback`)
     * @param toolsUsed the Fortis facts an answer was based on; empty for a question
     */
    public record Message(UUID id, String role, String text, List<String> toolsUsed, boolean fallback, Instant createdAt) {
    }
}
