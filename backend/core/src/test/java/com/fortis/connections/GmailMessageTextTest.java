package com.fortis.connections;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** GmailMessageText with synthetic Gmail payloads (no network, no real email). */
class GmailMessageTextTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private static String b64(String text) {
        return Base64.getUrlEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)); // with padding, as Gmail sometimes sends
    }

    private JsonNode payload(String body) {
        return json.readTree(body);
    }

    @Test
    void findsThePlainTextInsideNestedMultipartAndSkipsAttachments() {
        var text = GmailMessageText.of(payload("""
                {"mimeType":"multipart/mixed","headers":[{"name":"Subject","value":"Reçu Deezer"},
                  {"name":"From","value":"\\"Deezer\\" <no-reply@deezer.example>"},{"name":"Received","value":"secret relay"}],
                 "parts":[{"mimeType":"text/plain","filename":"invoice.txt","body":{"data":"%s"}},
                          {"mimeType":"multipart/alternative","parts":[
                             {"mimeType":"text/plain","filename":"","body":{"data":"%s"}}]}]}"""
                .formatted(b64("ATTACHMENT"), b64("Deezer Premium\r\n\r\n\r\n  Total : 64,99 DH  "))));

        assertThat(text).isPresent();
        assertThat(text.get()).contains("Subject: Reçu Deezer").contains("From: \"Deezer\"").contains("Deezer Premium\n\nTotal : 64,99 DH")
                .doesNotContain("ATTACHMENT").doesNotContain("no-reply@deezer.example").doesNotContain("secret relay");
    }

    @Test
    void anHtmlOnlyEmailIsReducedToText() {
        var text = GmailMessageText.of(payload("""
                {"mimeType":"text/html","headers":[],"body":{"data":"%s"}}"""
                .formatted(b64("<head><title>x</title></head><script>alert(1)</script><table><tr><td>Spotify&nbsp;Premium</td></tr>"
                        + "<tr><td>€10.99</td></tr></table>"))));

        assertThat(text.get()).contains("Spotify Premium").contains("€10.99").doesNotContain("alert").doesNotContain("<td>");
    }

    @Test
    void aMessageWithoutABodyGivesNothing() {
        assertThat(GmailMessageText.of(payload("{\"mimeType\":\"image/png\",\"headers\":[],\"body\":{\"size\":0}}"))).isEmpty();
        assertThat(GmailMessageText.of(payload("{\"mimeType\":\"text/plain\",\"body\":{\"data\":\"%%%\"}}"))).isEmpty();
    }

    @Test
    void aHugeEmailIsCutAtTheReceiptLimit() {
        var text = GmailMessageText.of(payload("{\"mimeType\":\"text/plain\",\"body\":{\"data\":\"%s\"}}".formatted(b64("a".repeat(50_000)))));
        assertThat(text.get()).hasSize(GmailMessageText.MAX_CHARS);
    }
}
