package com.fortis.common.ai;

/**
 * The private Python AI service could not give a usable answer now (down, timeout, error status,
 * unreadable JSON). Callers treat it as "try again later".
 *
 * {@link #code()} is a short, safe code (AI_UNREACHABLE, AI_HTTP_503, …) that can be stored in
 * outbox_events.error_status. It never contains the request or response body.
 */
public class AiServiceException extends RuntimeException {

    private final String code;
    private final java.time.Duration retryAfter;

    public AiServiceException(String code, Throwable cause) {
        this(code, cause, null);
    }

    /** @param retryAfter how long the AI service asked us to wait (its Retry-After header), or null */
    public AiServiceException(String code, Throwable cause, java.time.Duration retryAfter) {
        super("AI service unavailable: " + code, cause);
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public AiServiceException(String code) {
        this(code, null);
    }

    public String code() {
        return code;
    }

    /** The AI service's Retry-After (e.g. the model provider's daily limit is used up), or null. */
    public java.time.Duration retryAfter() {
        return retryAfter;
    }
}
