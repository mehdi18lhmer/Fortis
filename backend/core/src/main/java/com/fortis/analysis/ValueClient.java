package com.fortis.analysis;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/**
 * STEP B — POST /v1/value/assess on the private Python service.
 *
 * A class, not an interface + implementation this time: tests replace it with @MockitoBean
 * directly (Mockito can mock a class too). One less file when there is only one real version.
 */
@Component
public class ValueClient {

    private final AiServiceHttp http;

    public ValueClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.ai.timeout:PT30S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    /** @throws AiServiceException when Python could not answer (retry later, write nothing) */
    public ValueAssessResponse assess(ValueAssessRequest request) {
        ValueAssessResponse response = http.post("/v1/value/assess", request, ValueAssessResponse.class);
        if (!AnalysisRunRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())
                || response.assessments() == null) {
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }
}
