package com.fortis.research;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/**
 * POST /v1/research/lookup, /v1/research/tax-lookup and /v1/research/news with the service token. A lookup runs several searches and model calls
 * (about 10-70 s live), so its read timeout is long; it runs in ResearchWorker, never in a request.
 */
@Component
public class HttpResearchClient implements ResearchClient {

    private final AiServiceHttp http;
    private final AiServiceHttp taxHttp;

    public HttpResearchClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.research.lookup-timeout:PT150S}") Duration timeout,
            @Value("${fortis.research.tax-lookup-timeout:PT240S}") Duration taxTimeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
        // Longer: the VAT lookup may read a tax code PDF (its own budget is 200 s on the AI service, ADR 0017). Still
        // below the worker's 5-minute lease, so a slow lookup is never run twice at once.
        this.taxHttp = new AiServiceHttp(baseUrl, serviceToken, taxTimeout);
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
        TaxLookupResponse response = taxHttp.post("/v1/research/tax-lookup", request, TaxLookupResponse.class);
        if (response.status() == null || response.findings() == null
                || !LookupRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }

    @Override
    public NewsResponse news(NewsRequest request) {
        NewsResponse response = http.post("/v1/research/news", request, NewsResponse.class);
        if (response.status() == null || response.items() == null
                || !LookupRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
