package com.fortis.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fortis.common.ai.AiServiceException;
import com.sun.net.httpserver.HttpServer;

/**
 * STEP B — ValueClient against a REAL captured Python response
 * (src/test/resources/contracts/value-assess-response.json), and the JSON Java sends.
 */
class ValueClientTest {

    private HttpServer server;
    private final AtomicReference<String> received = new AtomicReference<>();

    @BeforeEach
    void start() throws IOException {
        String answer = Files.readString(Path.of("src/test/resources/contracts/value-assess-response.json"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/value/assess", exchange -> {
            received.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private ValueClient client() {
        return new ValueClient("http://127.0.0.1:" + server.getAddress().getPort(), "token", Duration.ofSeconds(5));
    }

    private static ValueAssessRequest request(String requestId) {
        return new ValueAssessRequest(AnalysisRunRequest.SCHEMA_VERSION, requestId, List.of(
                new ValueAssessRequest.Item("sub-high", new ValueAssessRequest.Price("79.99", "MAD", "MONTHLY"),
                        new ValueAssessRequest.Questionnaire("q-1", "questionnaire-v1", 5, 4, "MANAGEABLE", "HARD", null))));
    }

    @Test
    void readsTheRealPythonContractAndSendsSnakeCase() {
        ValueAssessResponse response = client().assess(request("value:contract-1"));

        assertThat(response.policyVersion()).isEqualTo("value-v1-draft");
        assertThat(response.policyStatus()).isEqualTo("DRAFT");
        var high = response.assessments().getFirst();
        assertThat(high.level()).isEqualTo("HIGH");
        assertThat(high.provisional()).isTrue();
        assertThat(high.usageMissing()).isTrue();
        assertThat(high.reasons()).contains("POLICY_DRAFT", "STRONG_DECLARED_VALUE");
        assertThat(high.financial().monthlyEquivalentDisplay()).isEqualTo("79.99");
        assertThat(response.assessments().get(1).level()).isEqualTo("INSUFFICIENT_EVIDENCE");

        assertThat(received.get()).contains("\"request_id\":\"value:contract-1\"", "\"questionnaire_version\":\"questionnaire-v1\"",
                "\"billing_cycle\":\"MONTHLY\"").doesNotContain("notes");
    }

    @Test
    void anAnswerForAnotherRequestIsRefused() {
        assertThatThrownBy(() -> client().assess(request("value:other")))
                .satisfies(e -> assertThat(((AiServiceException) e).code()).isEqualTo("AI_BAD_RESPONSE"));
    }
}
