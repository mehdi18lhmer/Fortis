package com.fortis.common.ai;

import java.io.IOException;
import java.time.Duration;

import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * One small HTTP helper for every call to the private Python AI service (ARCHITECTURE.md §11.2).
 * HttpDiscoveryClient and HttpAnalysisClient both use it, so the security and error rules live in
 * ONE place:
 *
 *   - every call carries X-Fortis-Service-Token (Python refuses calls without it);
 *   - connect and read timeouts are always set (§11.3);
 *   - every failure becomes an AiServiceException with a safe code — never the response body,
 *     which could echo personal data.
 *
 * It is a plain class, not a Spring bean: each client creates its own with its own timeout.
 */
public class AiServiceHttp {

    public static final String TOKEN_HEADER = "X-Fortis-Service-Token";

    private final RestClient http;
    private final boolean configured;

    public AiServiceHttp(String baseUrl, String serviceToken, Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(readTimeout);
        this.configured = serviceToken != null && !serviceToken.isBlank();
        this.http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader(TOKEN_HEADER, serviceToken == null ? "" : serviceToken)
                .build();
    }

    /**
     * POSTs {@code body} as JSON to {@code path} and reads the JSON answer as {@code type}.
     *
     * @throws AiServiceException AI_NOT_CONFIGURED, AI_HTTP_&lt;status&gt;, AI_UNREACHABLE or AI_BAD_RESPONSE
     */
    /** Retry-After in whole seconds (the only form the AI service sends), or null. */
    static java.time.Duration retryAfter(RestClientResponseException e) {
        String value = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (value == null || !value.strip().matches("\\d{1,9}")) {
            return null;
        }
        return java.time.Duration.ofSeconds(Long.parseLong(value.strip()));
    }

    public <T> T post(String path, Object body, Class<T> type) {
        if (!configured) {
            throw new AiServiceException("AI_NOT_CONFIGURED");
        }
        T response;
        try {
            response = http.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve() // a 4xx/5xx answer becomes a RestClientResponseException
                    .body(type);
        } catch (RestClientResponseException e) {
            // Keep only the status code (and a Retry-After header); the body could echo parts of the request.
            throw new AiServiceException("AI_HTTP_" + e.getStatusCode().value(), e, retryAfter(e));
        } catch (ResourceAccessException e) {
            throw new AiServiceException("AI_UNREACHABLE", e); // down, refused, timeout
        } catch (RestClientException e) {
            // A network problem (e.g. a read timeout) can surface while the body is being read;
            // its root cause is then an IOException. Anything else: not the JSON we expect.
            String code = e.getMostSpecificCause() instanceof IOException ? "AI_UNREACHABLE" : "AI_BAD_RESPONSE";
            throw new AiServiceException(code, e);
        }
        if (response == null) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
