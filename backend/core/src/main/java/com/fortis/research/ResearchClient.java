package com.fortis.research;

import com.fortis.common.ai.AiServiceException;

/** The Research Agent's price lookup on the private AI service. Tests replace it with a fake. */
public interface ResearchClient {

    /** @throws AiServiceException when the AI service cannot answer now (code says why) */
    LookupResponse lookup(LookupRequest request);
}
