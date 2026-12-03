package com.fortis.discovery;

/**
 * The Discovery Agent could not give a usable answer right now. The outbox worker retries later.
 *
 * {@link #code()} is a short, safe code stored in outbox_events.error_status. It never contains
 * the receipt text or a raw error body (which could echo personal data).
 */
public class DiscoveryUnavailableException extends RuntimeException {

    private final String code;

    public DiscoveryUnavailableException(String code, Throwable cause) {
        super("Discovery agent unavailable: " + code, cause);
        this.code = code;
    }

    public DiscoveryUnavailableException(String code) {
        this(code, null);
    }

    public String code() {
        return code;
    }
}
