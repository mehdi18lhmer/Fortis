package com.fortis.connections;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Gmail connection settings (ARCHITECTURE.md §3.1, §20 "keep OAuth behind a feature flag until Google
 * review succeeds"). Secrets come from the environment / secret manager, never from source.
 *
 *   fortis.gmail.enabled          the feature flag; false outside dev until Google approves the app
 *   fortis.gmail.client-id        Google OAuth client ID ("Web application" type)
 *   fortis.gmail.client-secret    its secret
 *   fortis.gmail.redirect-uri     this backend's callback, registered in Google Cloud
 *   fortis.gmail.return-prefixes  where the browser may be sent back after Google (the app's own
 *                                 deep links only: an allowlist, so the callback is no open redirect)
 *   fortis.gmail.scan-window      how far back a scan looks; fortis.gmail.scan-max-messages per scan
 */
@Component
public class GmailSettings {

    /** Read-only Gmail: the least privilege that can read billing emails (§3.1 safeguards). */
    public static final String SCOPE = "https://www.googleapis.com/auth/gmail.readonly";

    private final boolean enabled;
    private final String clientId;
    private final String clientSecret;
    private final URI redirectUri;
    private final List<String> returnPrefixes;
    private final Duration scanWindow;
    private final int scanMaxMessages;

    public GmailSettings(@Value("${fortis.gmail.enabled:false}") boolean enabled,
            @Value("${fortis.gmail.client-id:}") String clientId,
            @Value("${fortis.gmail.client-secret:}") String clientSecret,
            @Value("${fortis.gmail.redirect-uri:http://localhost:8080/v1/connections/email/callback}") URI redirectUri,
            @Value("${fortis.gmail.return-prefixes:ma.fortis.app://}") List<String> returnPrefixes,
            @Value("${fortis.gmail.scan-window:P180D}") Duration scanWindow,
            @Value("${fortis.gmail.scan-max-messages:30}") int scanMaxMessages) {
        this.enabled = enabled;
        this.clientId = clientId.strip();
        this.clientSecret = clientSecret.strip();
        this.redirectUri = redirectUri;
        this.returnPrefixes = returnPrefixes.stream().map(String::strip).filter(p -> !p.isEmpty()).toList();
        this.scanWindow = scanWindow;
        this.scanMaxMessages = scanMaxMessages;
    }

    /** On, and every credential is present. */
    public boolean ready() {
        return enabled && !clientId.isEmpty() && !clientSecret.isEmpty();
    }

    public String clientId() {
        return clientId;
    }

    public String clientSecret() {
        return clientSecret;
    }

    public URI redirectUri() {
        return redirectUri;
    }

    public int scanMaxMessages() {
        return scanMaxMessages;
    }

    public long scanWindowDays() {
        return Math.max(1, scanWindow.toDays());
    }

    /**
     * True only for a plain app deep link that starts with an allowed prefix: no query, fragment,
     * spaces or credentials, at most 300 characters. Anything else could send the user elsewhere.
     */
    public boolean isAllowedReturnUri(String uri) {
        if (uri == null || uri.length() > 300 || uri.isBlank()
                || uri.chars().anyMatch(c -> c <= ' ' || c == '?' || c == '#' || c == '@' || c == '\\')) {
            return false;
        }
        return returnPrefixes.stream().anyMatch(uri::startsWith);
    }
}
