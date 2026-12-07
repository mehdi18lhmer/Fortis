package com.fortis.connections;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.json.JsonMapper;

@RestController
public class ForwardedEmailWebhookController {

    private static final int MAX_BODY_BYTES = 30_000;
    private static final Duration MAX_CLOCK_SKEW = Duration.ofMinutes(5);

    private final ForwardingSettings settings;
    private final ForwardingService forwarding;
    private final JsonMapper json;
    private final Clock clock;

    public ForwardedEmailWebhookController(ForwardingSettings settings, ForwardingService forwarding,
            JsonMapper json, Clock clock) {
        this.settings = settings;
        this.forwarding = forwarding;
        this.json = json;
        this.clock = clock;
    }

    public record InboundEmail(String messageId, String recipient, String text) {
    }

    public record Accepted(boolean accepted) {
    }

    @PostMapping("/v1/webhooks/forwarded-email")
    public Accepted receive(@RequestHeader("X-Fortis-Sent-At") String sentAt,
            @RequestHeader("X-Fortis-Signature") String signature,
            @RequestBody byte[] body) {
        if (!settings.ready()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Forwarding is not configured");
        }
        if (body.length == 0 || body.length > MAX_BODY_BYTES || !validSignature(sentAt, signature, body)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid webhook authentication");
        }
        InboundEmail email;
        try {
            email = json.readValue(body, InboundEmail.class);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid inbound email payload");
        }
        if (email == null || email.messageId() == null || email.messageId().isBlank()
                || email.messageId().length() > 200 || email.recipient() == null
                || email.recipient().length() > 320 || email.text() == null || email.text().isBlank()
                || email.text().length() > 20_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid inbound email payload");
        }
        forwarding.accept(email.recipient(), email.messageId(), email.text());
        return new Accepted(true);
    }

    private boolean validSignature(String sentAt, String signature, byte[] body) {
        if (sentAt == null || signature == null || !signature.matches("^sha256=[a-f0-9]{64}$")) {
            return false;
        }
        long epoch;
        try {
            epoch = Long.parseLong(sentAt);
        } catch (NumberFormatException e) {
            return false;
        }
        Instant timestamp;
        try {
            timestamp = Instant.ofEpochSecond(epoch);
        } catch (RuntimeException e) {
            return false;
        }
        if (Duration.between(timestamp, clock.instant()).abs().compareTo(MAX_CLOCK_SKEW) > 0) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(settings.webhookSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((sentAt + ".").getBytes(StandardCharsets.US_ASCII));
            byte[] expected = mac.doFinal(body);
            byte[] supplied = HexFormat.of().parseHex(signature.substring("sha256=".length()));
            return MessageDigest.isEqual(expected, supplied);
        } catch (java.security.GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}
