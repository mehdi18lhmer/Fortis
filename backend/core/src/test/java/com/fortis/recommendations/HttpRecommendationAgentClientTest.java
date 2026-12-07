package com.fortis.recommendations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fortis.common.ai.AiServiceException;
import com.sun.net.httpserver.HttpServer;

/**
 * HttpRecommendationAgentClient over real HTTP, answering with the SHARED contract fixture
 * (docs/contracts/ai-api-v1/recommendations-generate/response-analysis-v1.json, which the Python tests
 * prove is what the real route returns).
 */
class HttpRecommendationAgentClientTest {

    private static final String REQUEST_ID = "recommendation:analysis:00000000-0000-4000-8000-00000000b101";
    private static final Path FIXTURE =
            Path.of("../../docs/contracts/ai-api-v1/recommendations-generate/response-analysis-v1.json");

    private HttpServer server;
    private final AtomicReference<String> received = new AtomicReference<>();
    private final AtomicReference<String> token = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String body;
    private volatile long delayMs;

    @BeforeEach
    void start() throws IOException {
        body = Files.readString(FIXTURE);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/recommendations/generate", exchange -> {
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            token.set(exchange.getRequestHeaders().getFirst("X-Fortis-Service-Token"));
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private HttpRecommendationAgentClient client(Duration timeout) {
        return new HttpRecommendationAgentClient("http://127.0.0.1:" + server.getAddress().getPort(), "token", timeout);
    }

    private static RecommendationGenerateRequest request(String requestId) {
        return new RecommendationGenerateRequest(RecommendationGenerateRequest.SCHEMA_VERSION, requestId,
                LocalDate.parse("2026-12-06"), true, List.of(new RecommendationGenerateRequest.Item(
                        "00000000-0000-4000-8000-00000000c101", "Spotify", null, "LIKELY",
                        new RecommendationGenerateRequest.Price("59.9900", "MAD", "MONTHLY"),
                        new RecommendationGenerateRequest.Assessment("HIGH", "PARTIAL", true, true, "value-v1-draft",
                                List.of("POLICY_DRAFT")),
                        null, null, null, null)));
    }

    @Test
    void readsTheRealContractAndSendsSnakeCaseWithTheServiceToken() {
        RecommendationGenerateResponse response = client(Duration.ofSeconds(5)).generate(request(REQUEST_ID));

        assertThat(response.items()).hasSize(3);
        assertThat(response.items().getFirst().status()).isEqualTo("VALIDATED");
        assertThat(response.items().get(2).rejectionReasons()).contains("UNCERTAINTY_NOT_STATED");
        assertThat(response.agent().modelId()).isEqualTo("openai/gpt-oss-120b");
        assertThat(token.get()).isEqualTo("token");
        assertThat(received.get()).contains("\"request_id\":\"" + REQUEST_ID + "\"", "\"as_of\":\"2026-12-06\"",
                "\"includes_all_subscriptions\":true", "\"billing_cycle\":\"MONTHLY\"", "\"price_check\":null",
                "\"usage\":null").doesNotContain("user_id", "notes");
    }

    @Test
    void anAnswerForAnotherRequestIsRefused() {
        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).generate(request("recommendation:analysis:other")))
                .isInstanceOf(AiServiceException.class).extracting("code").isEqualTo("AI_BAD_RESPONSE");
    }

    @Test
    void anAnswerThatDoesNotSayWhichModelWroteItIsRefused() {
        body = body.replace("\"model_id\": \"openai/gpt-oss-120b\"", "\"model_id\": \" \"");
        assertThat(body).contains("\"model_id\": \" \"");

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).generate(request(REQUEST_ID)))
                .isInstanceOf(AiServiceException.class).extracting("code").isEqualTo("AI_BAD_RESPONSE");
    }

    @Test
    void a503KeepsOnlyItsStatusCode() {
        status = 503;
        body = "{\"detail\":\"LLM_CALL_FAILED\"}";

        assertThatThrownBy(() -> client(Duration.ofSeconds(5)).generate(request(REQUEST_ID)))
                .isInstanceOf(AiServiceException.class).extracting("code").isEqualTo("AI_HTTP_503");
    }

    @Test
    void aSlowAnswerIsATimeoutTheAgentCanRecognise() {
        delayMs = 1_500;

        assertThatThrownBy(() -> client(Duration.ofMillis(300)).generate(request(REQUEST_ID)))
                .isInstanceOf(AiServiceException.class)
                .satisfies(e -> assertThat(RecommendationAgent.timedOut(e)).isTrue());
    }
}
