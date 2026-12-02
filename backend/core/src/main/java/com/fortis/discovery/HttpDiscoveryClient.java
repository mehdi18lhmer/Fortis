package com.fortis.discovery;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * STEP 3 — Calls the private Python AI service over HTTP (ARCHITECTURE.md §11.2).
 *
 * RestClient is Spring's HTTP client: you describe the request (method, URL, body), call
 * retrieve(), and it converts the JSON answer into a Java record with Jackson.
 *
 * Service-to-service security (§11.2 "least-privilege service-to-service credentials"): every
 * call carries the header X-Fortis-Service-Token. Python refuses calls without the right token.
 * The token comes from configuration (the .env file), never from the source code.
 * (Later, in a real deployment: private network + mTLS or signed tokens.)
 */
@Component
public class HttpDiscoveryClient implements DiscoveryClient {

    static final String TOKEN_HEADER = "X-Fortis-Service-Token";

    private final RestClient http;
    private final boolean configured;

    public HttpDiscoveryClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.ai.timeout:PT30S}") Duration timeout) {
        // Timeouts are mandatory (§11.3): without them one stuck Python call could block a
        // worker thread forever.
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(timeout);

        this.configured = serviceToken != null && !serviceToken.isBlank();
        this.http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader(TOKEN_HEADER, serviceToken)
                .build();
    }

    @Override
    public ExtractionResponse extract(ExtractionRequest request) {
        if (!configured) {
            throw new DiscoveryUnavailableException("AI_NOT_CONFIGURED");
        }
        ExtractionResponse response;
        try {
            response = http.post()
                    .uri("/v1/discovery/extract")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve() // a 4xx/5xx answer becomes a RestClientResponseException
                    .body(ExtractionResponse.class);
        } catch (RestClientResponseException e) {
            // Keep only the status code; the body could echo parts of the receipt.
            throw new DiscoveryUnavailableException("AI_HTTP_" + e.getStatusCode().value(), e);
        } catch (ResourceAccessException e) {
            throw new DiscoveryUnavailableException("AI_UNREACHABLE", e); // down, refused, timeout
        } catch (RestClientException e) {
            // A network problem (e.g. a read timeout) can surface while the body is being read;
            // its root cause is then an IOException. Anything else: not the JSON we expect.
            String code = e.getMostSpecificCause() instanceof java.io.IOException ? "AI_UNREACHABLE" : "AI_BAD_RESPONSE";
            throw new DiscoveryUnavailableException(code, e);
        }
        if (response == null || response.status() == null
                || !ExtractionRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            // Never trust an answer we cannot match to our question.
            throw new DiscoveryUnavailableException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
