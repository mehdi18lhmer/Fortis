package com.fortis.chat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The answer of POST /v1/chat/messages.
 *
 * @param sessionId send it back to continue the same conversation
 * @param messageId the stored assistant message
 * @param answer    the text to show
 * @param toolsUsed the Fortis facts the answer is based on, in call order (e.g. get_subscriptions)
 * @param fallback  true when the assistant could not answer (AI down, refused answer, too many steps):
 *                  `answer` is then Fortis's fixed fallback text, not a model's
 * @param actions   buttons to show under the answer (ADR 0009), chosen by fixed rules from the tool results;
 *                  empty on a fallback
 */
public record ChatReply(UUID sessionId, UUID messageId, String answer, List<String> toolsUsed, boolean fallback,
        Instant createdAt, List<ChatAction> actions) {
}
