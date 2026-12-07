package com.fortis.research;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/**
 * POST /v1/research/lookup and /v1/research/tax-lookup with the service token. A lookup runs several searches and model calls
 * (about 10-70 s live), so its read timeout is long; it runs in ResearchWorker, never in a request.
 */
@Component
public class HttpResearchClient implements ResearchClient {

    private final AiServiceHttp http;

    public HttpResearchClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.research.lookup-timeout:PT150S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    @Override
    public LookupResponse lookup(LookupRequest request) {
        LookupResponse response = http.post("/v1/research/lookup", request, LookupResponse.class);
        if (response.status() == null || response.findings() == null
                || !LookupRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }

    @Override
    public TaxLookupResponse taxLookup(TaxLookupRequest request) {
        TaxLookupResponse response = http.post("/v1/research/tax-lookup", request, TaxLookupResponse.class);
        if (response.status() == null || response.findings() == null
                || !LookupRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
