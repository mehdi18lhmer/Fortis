package com.fortis.chat;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * The body of POST /v1/chat/messages.
 *
 * @param sessionId the conversation to continue; null to start a new one. It must be this user's (else 404).
 * @param message   the user's question, 1 to 2000 characters
 */
public record ChatRequest(
        UUID sessionId,
        @NotBlank(message = "message is required")
        @Size(max = 2000, message = "message must be at most 2000 characters")
        String message) {
}
