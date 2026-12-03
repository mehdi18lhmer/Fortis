package com.fortis.analysis;

/**
 * STEP A — "Run the deterministic analysis for this user's data." An interface (like
 * DiscoveryClient), so tests can use a Mockito mock instead of the Python service.
 */
public interface AnalysisClient {

    /**
     * @throws com.fortis.common.ai.AiServiceException when the AI service could not answer;
     *         the caller retries later and keeps all existing data unchanged (§8.1 error behavior)
     */
    AnalysisRunResponse run(AnalysisRunRequest request);
}
