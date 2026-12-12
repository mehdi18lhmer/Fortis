package com.fortis.research;

import com.fortis.common.ai.AiServiceException;

/** The Research Agent's lookups on the private AI service. Tests replace it with a fake. */
public interface ResearchClient {

    /** @throws AiServiceException when the AI service cannot answer now (code says why) */
    LookupResponse lookup(LookupRequest request);

    /** The country's VAT rates (ADR 0017). @throws AiServiceException when the AI service cannot answer now */
    TaxLookupResponse taxLookup(TaxLookupRequest request);

    /** Recent news about a provider (ADR 0018). @throws AiServiceException when the AI service cannot answer now */
    NewsResponse news(NewsRequest request);
}
