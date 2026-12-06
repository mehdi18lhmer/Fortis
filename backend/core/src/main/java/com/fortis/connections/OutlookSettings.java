package com.fortis.connections;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Microsoft identity and Graph settings; the authority is fixed to the multi-tenant common endpoint. */
@Component
public class OutlookSettings {

    private final boolean enabled;
    private final String clientId;
    private final String clientSecret;
    private final URI redirectUri;
    private final List<String> returnPrefixes;
    private final Duration scanWindow;
    private final int scanMaxMessages;

    public OutlookSettings(@Value("${fortis.outlook.enabled:false}") boolean enabled,
            @Value("${fortis.outlook.client-id:}") String clientId,
            @Value("${fortis.outlook.client-secret:}") String clientSecret,
            @Value("${fortis.outlook.redirect-uri:http://localhost:8080/v1/connections/outlook/callback}") URI redirectUri,
            @Value("${fortis.outlook.return-prefixes:ma.fortis.app://}") List<String> returnPrefixes,
            @Value("${fortis.outlook.scan-window:P180D}") Duration scanWindow,
            @Value("${fortis.outlook.scan-max-messages:30}") int scanMaxMessages) {
        if (scanWindow == null || scanWindow.isNegative() || scanWindow.isZero()
                || scanMaxMessages < 1 || scanMaxMessages > 100) {
            throw new IllegalArgumentException("Outlook scan window and message limit must be positive and bounded");
        }
        this.enabled = enabled;
        this.clientId = clientId.strip();
        this.clientSecret = clientSecret.strip();
        this.redirectUri = redirectUri;
        this.returnPrefixes = returnPrefixes.stream().map(String::strip).filter(p -> !p.isEmpty()).toList();
        this.scanWindow = scanWindow;
        this.scanMaxMessages = scanMaxMessages;
    }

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

    public boolean isAllowedReturnUri(String uri) {
        if (uri == null || uri.length() > 300 || uri.isBlank()
                || uri.chars().anyMatch(c -> c <= ' ' || c == '?' || c == '#' || c == '@' || c == '\\')) {
            return false;
        }
        return returnPrefixes.stream().anyMatch(uri::startsWith);
    }
}
