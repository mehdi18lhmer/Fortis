package com.fortis.discovery;

/**
 * STEP 3 — "Ask the Discovery Agent to read this receipt."
 *
 * An interface again (like ReceiptRepository): DiscoveryService does not care HOW the agent is
 * reached. In the app it is HttpDiscoveryClient (HTTP to Python). In tests it is a Mockito mock,
 * so tests never need Python, Groq or the internet.
 */
public interface DiscoveryClient {

    /**
     * @throws DiscoveryUnavailableException if the agent could not answer (down, timeout, bad
     *         answer). The caller treats this as "try again later", never as "no subscription".
     */
    ExtractionResponse extract(ExtractionRequest request);
}
