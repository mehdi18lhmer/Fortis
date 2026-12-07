package com.fortis.connections;

/** The errors of the connections module; ApiExceptionHandler turns each into a problem+json answer. */
public final class ConnectionExceptions {

    private ConnectionExceptions() {
    }

    /** 503: the Gmail connection is switched off, or a credential / the encryption key is missing. */
    public static class GmailUnavailable extends RuntimeException {
        public GmailUnavailable() {
            super("The Gmail connection is not available on this server.");
        }
    }

    /** 503: the Outlook connection is switched off, or a credential / the encryption key is missing. */
    public static class OutlookUnavailable extends RuntimeException {
        public OutlookUnavailable() {
            super("The Outlook connection is not available on this server.");
        }
    }

    /** 400: the app asked to come back to an address that is not one of its own deep links. */
    public static class InvalidReturnUri extends RuntimeException {
        public InvalidReturnUri() {
            super("returnUri must be one of the app's own links.");
        }
    }

    /** 404: no such connection for this user (another user's id looks exactly like a missing one). */
    public static class ConnectionNotFound extends RuntimeException {
        public ConnectionNotFound() {
            super("No such connection.");
        }
    }
}
