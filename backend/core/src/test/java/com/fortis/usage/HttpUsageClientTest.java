package com.fortis.usage;

import static org.assertj.core.api.Assertions.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;
import java.util.List;
import org.junit.jupiter.api.Test;
import com.sun.net.httpserver.HttpServer;
import com.fortis.common.ai.AiServiceException;

class HttpUsageClientTest {
    @Test @SuppressWarnings("unchecked")
    void readsTheRealPythonContractAndRejectsMismatchedResponses() throws Exception {
        String fixture=Files.readString(Path.of("src/test/resources/contracts/usage-summary-response.json"));
        java.util.concurrent.atomic.AtomicReference<String> response=new java.util.concurrent.atomic.AtomicReference<>(fixture);
        java.util.concurrent.atomic.AtomicReference<String> requestBody=new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<String> header=new java.util.concurrent.atomic.AtomicReference<>();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/usage/summarize",e->{
            requestBody.set(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            header.set(e.getRequestHeaders().getFirst("X-Fortis-Service-Token"));
            byte[] bytes=response.get().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().add("Content-Type","application/json");e.sendResponseHeaders(200,bytes.length);
            e.getResponseBody().write(bytes);e.close();
        });
        server.start();
        try {
            var client=new HttpUsageClient("http://localhost:"+server.getAddress().getPort(),"usage-private",Duration.ofSeconds(5));
            var request=Map.<String,Object>of("schema_version","ai-api-v1","request_id","usage-contract","start",LocalDate.parse("2026-12-01"));
            var actual=client.summarize(request);
            assertThat(header.get()).isEqualTo("usage-private");
            assertThat(requestBody.get()).contains("2026-12-01");
            var services=(List<Map<String,Object>>)actual.get("services");
            var devices=(List<Map<String,Object>>)services.getFirst().get("devices");
            assertThat(devices.getFirst()).containsEntry("verified_zero_days",1).containsEntry("missing_days",1);
            response.set(fixture.replace("usage-contract","wrong-request"));
            assertThatThrownBy(()->client.summarize(request)).isInstanceOf(AiServiceException.class);
            response.set("{\"schema_version\":\"ai-api-v1\",\"request_id\":\"usage-contract\",\"services\":null}");
            assertThatThrownBy(()->client.summarize(request)).isInstanceOf(AiServiceException.class);
        } finally {server.stop(0);}
    }
}
