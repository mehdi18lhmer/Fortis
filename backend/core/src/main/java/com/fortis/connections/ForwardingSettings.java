package com.fortis.connections;

import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ForwardingSettings {

    private final boolean enabled;
    private final String domain;
    private final String webhookSecret;

    public ForwardingSettings(
            @Value("${fortis.forwarding.enabled:false}") boolean enabled,
            @Value("${fortis.forwarding.domain:}") String domain,
            @Value("${fortis.forwarding.webhook-secret:}") String webhookSecret) {
        this.enabled = enabled;
        this.domain = domain == null ? "" : domain.trim().toLowerCase(Locale.ROOT);
        this.webhookSecret = webhookSecret == null ? "" : webhookSecret;
    }

    public boolean ready() {
        return enabled && validDomain(domain) && webhookSecret.length() >= 32;
    }

    public String domain() {
        return domain;
    }

    public String webhookSecret() {
        return webhookSecret;
    }

    private static boolean validDomain(String value) {
        return value.length() <= 253 && value.matches("(?i)^[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?$")
                && !value.contains("..");
    }
}
