package com.fortis.voice;

import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * The body of POST /v1/voice/calls (ADR 0010).
 *
 * @param sessionId the conversation the spoken questions continue; null to start a new one. It must be this
 *                  user's and not expired (else 404).
 * @param language  the app's language: en, fr or ar. Fori's fixed spoken lines ("one moment", "too many
 *                  questions") use it.
 */
public record VoiceCallRequest(
        UUID sessionId,
        @NotNull(message = "language is required")
        @Pattern(regexp = "^(en|fr|ar)$", message = "language must be en, fr or ar")
        String language) {
}
