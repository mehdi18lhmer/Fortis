package com.fortis.discovery;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/**
 * STEP 3 — Calls the private Python AI service over HTTP (ARCHITECTURE.md §11.2).
 *
 * The HTTP details (service token header, timeouts, safe error codes) are in AiServiceHttp, which
 * HttpAnalysisClient shares. This class only knows the discovery endpoint and checks that the
 * answer matches the question.
 */
@Component
public class HttpDiscoveryClient implements DiscoveryClient {

    static final String TOKEN_HEADER = AiServiceHttp.TOKEN_HEADER;

    private final AiServiceHttp http;

    public HttpDiscoveryClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.ai.timeout:PT30S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    @Override
    public ExtractionResponse extract(ExtractionRequest request) {
        ExtractionResponse response;
        try {
            response = http.post("/v1/discovery/extract", request, ExtractionResponse.class);
        } catch (AiServiceException e) {
            throw new DiscoveryUnavailableException(e.code(), e);
        }
        if (response.status() == null
                || !ExtractionRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            // Never trust an answer we cannot match to our question.
            throw new DiscoveryUnavailableException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
