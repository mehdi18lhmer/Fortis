package com.fortis.usage;

import static org.assertj.core.api.Assertions.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import com.sun.net.httpserver.HttpServer;
import com.fortis.common.ai.AiServiceException;
import tools.jackson.databind.json.JsonMapper;

class HttpUsageClientTest {
    private final JsonMapper json=JsonMapper.builder().build();
    private final AtomicReference<String> response=new AtomicReference<>();
    private final AtomicReference<String> requestBody=new AtomicReference<>();
    private final AtomicReference<String> header=new AtomicReference<>();
    private HttpServer server;
    private String fixture;

    @BeforeEach void start() throws Exception {
        fixture=Files.readString(Path.of("src/test/resources/contracts/usage-summary-response.json"));
        response.set(fixture);
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/usage/summarize",e->{
            requestBody.set(new String(e.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            header.set(e.getRequestHeaders().getFirst("X-Fortis-Service-Token"));
            byte[] bytes=response.get().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().add("Content-Type","application/json");e.sendResponseHeaders(200,bytes.length);
            e.getResponseBody().write(bytes);e.close();
        });
        server.start();
    }
    @AfterEach void stop() {server.stop(0);}
    private HttpUsageClient client() {return new HttpUsageClient("http://localhost:"+server.getAddress().getPort(),"usage-private",Duration.ofSeconds(5));}
    private static Map<String,Object> request() {
        return Map.of("schema_version","ai-api-v1","request_id","usage-contract",
                "start",LocalDate.parse("2026-12-01"),"end",LocalDate.parse("2026-12-02"),"time_zone","UTC",
                "service_ids",List.of("com.test.music"),
                "devices",List.of(Map.of("device_id","phone","service_id","com.test.music","time_zone","UTC")));
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> service(Map<String,Object> body) {return (Map<String,Object>)((List<?>)body.get("services")).getFirst();}
    @SuppressWarnings("unchecked") private static Map<String,Object> device(Map<String,Object> body) {return (Map<String,Object>)((List<?>)service(body).get("devices")).getFirst();}
    @SuppressWarnings("unchecked") private static Map<String,Object> cross(Map<String,Object> body) {return (Map<String,Object>)service(body).get("cross_device");}
    static Stream<Arguments> malformed() {
        return Stream.of(
                entry("missing service",b->b.put("services",List.of())),
                entry("null service",b->b.put("services",Arrays.asList((Object)null))),
                entry("foreign service",b->service(b).put("service_id","another-account-service")),
                entry("duplicate service",b->b.put("services",List.of(service(b),service(b)))),
                entry("missing devices",b->service(b).remove("devices")),
                entry("foreign device",b->device(b).put("device_id","another-device")),
                entry("missing scoped device",b->service(b).put("devices",List.of())),
                entry("fractional seconds",b->device(b).put("observed_seconds_total",0.9)),
                entry("string seconds",b->device(b).put("observed_seconds_total","0")),
                entry("impossible zeros",b->device(b).put("verified_zero_days",3)),
                entry("negative days",b->device(b).put("missing_days",-1)),
                entry("invented adequacy",b->service(b).put("coverage_state","ADEQUATE_FOR_WINDOW")),
                entry("missing cross-device data",b->service(b).remove("cross_device")),
                entry("inconsistent exactness",b->cross(b).put("total_is_exact",false)),
                entry("invented cross-device totals",b->{cross(b).put("exact_seconds",999999999);cross(b).put("lower_bound_seconds",999999999);cross(b).put("upper_bound_seconds",999999999);}),
                entry("invalid limitations",b->service(b).put("limitations","none")),
                entry("wrong window",b->b.put("window",Map.of("start","2020-01-01","end","2026-12-02","time_zone","UTC"))),
                entry("partial response",b->b.put("services",List.of(Map.of("service_id","com.test.music"))))
        );
    }
    private static Arguments entry(String name,Consumer<Map<String,Object>> mutation) {return Arguments.of(name,mutation);}
    @ParameterizedTest(name="{0}") @MethodSource("malformed") @SuppressWarnings("unchecked")
    void rejectsMalformedOrUnscopedReports(String name,Consumer<Map<String,Object>> mutation) {
        Map<String,Object> body=json.readValue(fixture,Map.class);
        mutation.accept(body);response.set(json.writeValueAsString(body));
        assertThatThrownBy(()->client().summarize(request())).isInstanceOf(AiServiceException.class)
                .hasMessageContaining("AI_BAD_RESPONSE");
    }
    @Test @SuppressWarnings("unchecked") void readsTheRealPythonContractAndRejectsMismatchedResponses() {
        var actual=client().summarize(request());
        assertThat(header.get()).isEqualTo("usage-private");assertThat(requestBody.get()).contains("2026-12-01");
        assertThat(device(actual)).containsEntry("verified_zero_days",1).containsEntry("missing_days",1);
        response.set(fixture.replace("usage-contract","wrong-request"));
        assertThatThrownBy(()->client().summarize(request())).isInstanceOf(AiServiceException.class);
        response.set("{\"schema_version\":\"ai-api-v1\",\"request_id\":\"usage-contract\",\"services\":null}");
        assertThatThrownBy(()->client().summarize(request())).isInstanceOf(AiServiceException.class);
    }
}
