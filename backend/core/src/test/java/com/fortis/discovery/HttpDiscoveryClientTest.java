package com.fortis.discovery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * STEP 3 — HttpDiscoveryClient against a tiny fake "Python" HTTP server (built into the JDK).
 * Real HTTP, real JSON, real timeouts — but no Python, no Groq, no internet.
 */
class HttpDiscoveryClientTest {

    private HttpServer server;
    private final AtomicReference<String> receivedBody = new AtomicReference<>();
    private final AtomicReference<String> receivedToken = new AtomicReference<>();
    private volatile int answerStatus = 200;
    private volatile String answerBody = "";
    private volatile long delayMillis = 0;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/discovery/extract", this::handle);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        receivedToken.set(exchange.getRequestHeaders().getFirst(HttpDiscoveryClient.TOKEN_HEADER));
        receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] bytes = answerBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answerStatus, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    private HttpDiscoveryClient client(String token, Duration timeout) {
        return new HttpDiscoveryClient("http://127.0.0.1:" + server.getAddress().getPort(), token, timeout);
    }

    private static ExtractionRequest request(String requestId) {
        return new ExtractionRequest(ExtractionRequest.SCHEMA_VERSION, requestId, "PASTED_TEXT", "Canva Pro 110.00 MAD");
    }

    private static String completedAnswer(String requestId) {
        return """
                {"schema_version": "ai-api-v1", "request_id": "%s", "status": "COMPLETED",
                 "fields": {"merchant": {"value": "Canva", "quote": "Canva Pro"}, "renewal_date": null},
                 "abstention_reason": null,
                 "agent": {"model_id": "m", "prompt_version": "p1", "agent_version": "a1", "latency_ms": 12}}
                """.formatted(requestId);
    }

    @Test
    void sendsSnakeCaseJsonWithTheServiceTokenAndReadsTheAnswer() {
        answerBody = completedAnswer("req-1");

        ExtractionResponse response = client("secret-token", Duration.ofSeconds(5)).extract(request("req-1"));

        assertThat(receivedToken.get()).isEqualTo("secret-token");
        assertThat(receivedBody.get()).contains("\"schema_version\":\"ai-api-v1\"", "\"request_id\":\"req-1\"",
                "\"source_type\":\"PASTED_TEXT\"");
        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.fields().get("merchant").value()).isEqualTo("Canva");
        assertThat(response.fields().get("renewal_date")).isNull();
        assertThat(response.agent().latencyMs()).isEqualTo(12);
    }

    @Test
    void anErrorStatusBecomesARetryableCodeWithoutTheBody() {
        answerStatus = 503;
        answerBody = "{\"detail\": \"Canva Pro 110.00 MAD\"}";

        assertThatThrownBy(() -> client("t", Duration.ofSeconds(5)).extract(request("req-2")))
                .isInstanceOf(DiscoveryUnavailableException.class)
                .hasMessageNotContaining("Canva")
                .satisfies(e -> assertThat(((DiscoveryUnavailableException) e).code()).isEqualTo("AI_HTTP_503"));
    }

    @Test
    void anAnswerForAnotherRequestIsRefused() {
        answerBody = completedAnswer("someone-else");

        assertThatThrownBy(() -> client("t", Duration.ofSeconds(5)).extract(request("req-3")))
                .satisfies(e -> assertThat(((DiscoveryUnavailableException) e).code()).isEqualTo("AI_BAD_RESPONSE"));
    }

    @Test
    void garbageIsABadResponse() {
        answerBody = "this is not json";

        assertThatThrownBy(() -> client("t", Duration.ofSeconds(5)).extract(request("req-4")))
                .satisfies(e -> assertThat(((DiscoveryUnavailableException) e).code()).isEqualTo("AI_BAD_RESPONSE"));
    }

    @Test
    void aSlowAnswerTimesOut() {
        answerBody = completedAnswer("req-5");
        delayMillis = 1_500;

        assertThatThrownBy(() -> client("t", Duration.ofMillis(300)).extract(request("req-5")))
                .satisfies(e -> assertThat(((DiscoveryUnavailableException) e).code()).isEqualTo("AI_UNREACHABLE"));
    }

    @Test
    void withoutATokenNothingIsSent() {
        assertThatThrownBy(() -> client("", Duration.ofSeconds(5)).extract(request("req-6")))
                .satisfies(e -> assertThat(((DiscoveryUnavailableException) e).code()).isEqualTo("AI_NOT_CONFIGURED"));
        assertThat(receivedBody.get()).isNull();
    }
}
