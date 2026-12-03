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

    public AiServiceException(String code, Throwable cause) {
        super("AI service unavailable: " + code, cause);
        this.code = code;
    }

    public AiServiceException(String code) {
        this(code, null);
    }

    public String code() {
        return code;
    }
}
