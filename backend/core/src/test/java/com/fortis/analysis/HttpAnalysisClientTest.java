package com.fortis.analysis;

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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fortis.common.ai.AiServiceException;
import com.sun.net.httpserver.HttpServer;

/**
 * STEP A — HttpAnalysisClient against a fake server that answers with a REAL response captured from
 * the Python endpoint (src/test/resources/contracts/analysis-run-response.json). If Python's JSON
 * changes shape, this test shows whether Java can still read it.
 */
class HttpAnalysisClientTest {

    private static final String CONTRACT = "src/test/resources/contracts/analysis-run-response.json";

    private HttpServer server;
    private volatile String answer;
    private volatile int status = 200;

    @BeforeEach
    void start() throws IOException {
        answer = Files.readString(Path.of(CONTRACT));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/analysis/run", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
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

    private HttpAnalysisClient client() {
        return new HttpAnalysisClient("http://127.0.0.1:" + server.getAddress().getPort(), "token", Duration.ofSeconds(5));
    }

    private static AnalysisRunRequest request(String requestId) {
        return new AnalysisRunRequest(AnalysisRunRequest.SCHEMA_VERSION, requestId, "user-0001",
                LocalDate.parse("2026-12-18"), "Africa/Casablanca", List.of(), null);
    }

    @Test
    void readsTheRealPythonContract() {
        AnalysisRunResponse response = client().run(request("analysis:contract-1"));

        assertThat(response.status()).isEqualTo("COMPLETED");
        var canva = response.financial().items().stream().filter(i -> i.subscriptionId().equals("sub-canva")).findFirst().orElseThrow();
        assertThat(canva.monthlyEquivalentDisplay()).isEqualTo("110.00");
        assertThat(canva.annualEquivalent()).isEqualTo("1320.00");
        var unknown = response.financial().items().stream().filter(i -> i.subscriptionId().equals("sub-unknown")).findFirst().orElseThrow();
        assertThat(unknown.monthlyEquivalent()).isNull();
        assertThat(response.financial().totals()).singleElement()
                .satisfies(t -> assertThat(t.monthlyTotalDisplay()).isEqualTo("210.00"));

        var candidate = response.monitoring().candidates().getFirst();
        assertThat(candidate.kind()).isEqualTo("RENEWAL_UPCOMING");
        assertThat(candidate.targetDate()).isEqualTo(LocalDate.parse("2026-12-21"));
        assertThat(candidate.notifyOn()).isEqualTo(LocalDate.parse("2026-12-18"));
        assertThat(candidate.leadDays()).isEqualTo(3);
        assertThat(candidate.isCatchUp()).isFalse();

        var superseded = response.monitoring().superseded().getFirst();
        assertThat(superseded.reason()).isEqualTo("TARGET_DATE_CHANGED");
        assertThat(superseded.deliveryStatus()).isEqualTo("QUEUED");
        assertThat(response.monitoring().statuses()).extracting(AnalysisRunResponse.Status::outcome).contains("NO_DATE");
    }

    @Test
    void anAnswerForAnotherRequestIsRefused() {
        assertThatThrownBy(() -> client().run(request("analysis:someone-else")))
                .isInstanceOf(AiServiceException.class)
                .satisfies(e -> assertThat(((AiServiceException) e).code()).isEqualTo("AI_BAD_RESPONSE"));
    }

    @Test
    void a422BecomesASafeCode() {
        status = 422;
        answer = "{\"detail\": \"INVALID_ANALYSIS_REQUEST\"}";
        assertThatThrownBy(() -> client().run(request("analysis:contract-1")))
                .satisfies(e -> assertThat(((AiServiceException) e).code()).isEqualTo("AI_HTTP_422"));
    }
}
