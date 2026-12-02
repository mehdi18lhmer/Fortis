package com.fortis.analysis;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/** STEP A — POST /v1/analysis/run on the private Python service (via the shared AiServiceHttp). */
@Component
public class HttpAnalysisClient implements AnalysisClient {

    private final AiServiceHttp http;

    public HttpAnalysisClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.ai.timeout:PT30S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    @Override
    public AnalysisRunResponse run(AnalysisRunRequest request) {
        AnalysisRunResponse response = http.post("/v1/analysis/run", request, AnalysisRunResponse.class);
        if (!AnalysisRunRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())
                || response.status() == null || response.financial() == null || response.monitoring() == null) {
            // Never store an answer we cannot match to our question.
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
