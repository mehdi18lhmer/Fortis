package com.fortis.voice;

/** The errors of POST /v1/voice/calls; ApiExceptionHandler turns each into a problem+json answer. */
public final class VoiceExceptions {

    private VoiceExceptions() {
    }

    /** 503: voice calls are switched off on this server, or the Vapi secret is not configured. */
    public static class VoiceUnavailable extends RuntimeException {
        public VoiceUnavailable() {
            super("Voice calls with Fori are not available on this server.");
        }
    }

    /** 429: the user started too many voice calls in the last hour. */
    public static class VoiceRateLimited extends RuntimeException {
        public VoiceRateLimited() {
            super("Too many voice calls. Try again later.");
        }
    }
}
