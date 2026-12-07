package com.fortis.recommendations;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/**
 * POST /v1/recommendations/generate on the private Python service (ADR 0012).
 *
 * It has its OWN read timeout (fortis.recommendation.agent.timeout, 40 s): Python gives Groq 25 s with
 * no retry, so 40 s leaves room for the rest of the request (docs/contracts/ai-api-v1/README.md). The
 * Python test test_agent_call_budgets.py reads this property and fails if the two stop fitting.
 *
 * Only whole-answer checks live here. The per-item checks are in {@link RecommendationAgent}.
 * A class, not an interface: tests replace it with @MockitoBean (same as ValueClient).
 */
@Component
public class HttpRecommendationAgentClient {

    private final AiServiceHttp http;

    public HttpRecommendationAgentClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.recommendation.agent.timeout:PT40S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    /**
     * @throws AiServiceException no usable answer: down, timeout, 4xx/5xx, or an answer that is not for this
     *                            request or does not say which model and prompt wrote it (AI_BAD_RESPONSE)
     */
    public RecommendationGenerateResponse generate(RecommendationGenerateRequest request) {
        RecommendationGenerateResponse response = http.post("/v1/recommendations/generate", request,
                RecommendationGenerateResponse.class);
        RecommendationGenerateResponse.Agent agent = response.agent();
        if (!RecommendationGenerateRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())
                || response.items() == null
                || agent == null || blank(agent.modelId()) || blank(agent.promptVersion())
                || blank(agent.agentVersion())) {
            // Never store text we cannot match to our question, or text whose author we cannot record.
            throw new AiServiceException("AI_BAD_RESPONSE");
        }
        return response;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
