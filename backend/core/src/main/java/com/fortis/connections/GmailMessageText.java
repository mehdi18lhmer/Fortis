package com.fortis.connections;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;

/**
 * Turns one Gmail message payload into the plain text the Discovery Agent reads: the sender's
 * display name, the subject, the date and the body. Only what a receipt needs (§3.1 "retrieve only
 * the necessary fields"): no other headers, no attachments. text/plain is preferred; an HTML-only
 * email is reduced to its text. The result is cut at MAX_CHARS (the receipt limit).
 *
 * Pure code: tested with synthetic payloads in GmailMessageTextTest.
 */
public final class GmailMessageText {

    public static final int MAX_CHARS = com.fortis.ingestion.ReceiptRequest.TEXT_MAX_LENGTH;

    private static final Pattern DROP_BLOCKS = Pattern.compile("(?is)<(script|style|head)[^>]*>.*?</\\1>");
    private static final Pattern BREAKS = Pattern.compile("(?i)<\\s*(br|/p|/div|/tr|/li|/h[1-6])\\s*/?>");
    private static final Pattern TAGS = Pattern.compile("(?s)<[^>]+>");
    private static final Pattern BLANK_LINES = Pattern.compile("\\n\\s*\\n+");
    private static final Pattern SPACES = Pattern.compile("[ \\t\\x0B\\f\\r]+");
    private static final Pattern EMAIL_IN_FROM = Pattern.compile("\\s*<[^>]*>\\s*");

    private GmailMessageText() {
    }

    /** The text, or empty when the message has no readable body. */
    public static Optional<String> of(JsonNode payload) {
        String body = find(payload, "text/plain").orElseGet(() -> find(payload, "text/html").map(GmailMessageText::htmlToText).orElse(""));
        body = tidy(body);
        if (body.isBlank()) {
            return Optional.empty();
        }
        StringBuilder text = new StringBuilder();
        header(payload, "From").map(from -> EMAIL_IN_FROM.matcher(from).replaceAll(" ").strip())
                .filter(s -> !s.isEmpty()).ifPresent(from -> text.append("From: ").append(from).append('\n'));
        header(payload, "Subject").ifPresent(subject -> text.append("Subject: ").append(subject.strip()).append('\n'));
        header(payload, "Date").ifPresent(date -> text.append("Date: ").append(date.strip()).append('\n'));
        text.append('\n').append(body);
        String result = text.toString();
        return Optional.of(result.length() > MAX_CHARS ? result.substring(0, MAX_CHARS) : result);
    }

    /** First part of this MIME type, depth first (multipart/alternative and multipart/mixed alike). */
    private static Optional<String> find(JsonNode part, String mimeType) {
        if (part == null || part.isMissingNode() || part.isNull()) {
            return Optional.empty();
        }
        if (mimeType.equalsIgnoreCase(part.path("mimeType").asText()) && part.path("filename").asText("").isEmpty()) {
            Optional<String> data = decode(part.path("body").path("data").asText(""));
            if (data.isPresent()) {
                return data;
            }
        }
        for (JsonNode child : part.path("parts")) {
            Optional<String> found = find(child, mimeType);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private static Optional<String> decode(String base64Url) {
        if (base64Url.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new String(Base64.getUrlDecoder().decode(base64Url.replace('=', ' ').strip()), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    static String htmlToText(String html) {
        String s = DROP_BLOCKS.matcher(html).replaceAll(" ");
        s = BREAKS.matcher(s).replaceAll("\n");
        s = TAGS.matcher(s).replaceAll(" ");
        return s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&euro;", "€");
    }

    private static String tidy(String text) {
        String s = SPACES.matcher(text.replace("\r\n", "\n")).replaceAll(" ");
        s = s.lines().map(String::strip).reduce((a, b) -> a + "\n" + b).orElse("");
        return BLANK_LINES.matcher(s).replaceAll("\n\n").strip();
    }

    private static Optional<String> header(JsonNode payload, String name) {
        for (JsonNode h : payload.path("headers")) {
            if (name.equalsIgnoreCase(h.path("name").asText())) {
                String value = h.path("value").asText("");
                return value.isBlank() ? Optional.empty() : Optional.of(value.length() > 300 ? value.substring(0, 300) : value);
            }
        }
        return Optional.empty();
    }
}
