package com.fortis.voice;

import java.time.Instant;

/**
 * The answer of POST /v1/voice/calls (ADR 0010).
 *
 * @param voiceToken the one-call token the app gives Vapi in {@code assistantOverrides.metadata.fortisVoiceToken}.
 *                   Fortis keeps only its SHA-256 hash, so it is shown here once.
 * @param expiresAt  after this, Fori no longer answers this call (the app starts a new one)
 */
public record VoiceCallStarted(String voiceToken, Instant expiresAt) {
}
