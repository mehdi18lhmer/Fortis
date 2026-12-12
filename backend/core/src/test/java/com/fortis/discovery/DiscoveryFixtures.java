package com.fortis.discovery;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.fortis.discovery.ExtractionResponse.AgentInfo;
import com.fortis.discovery.ExtractionResponse.ExtractedField;
import com.fortis.ingestion.ReceiptRequest;
import com.fortis.ingestion.ReceiptService;

/**
 * Shared helpers for the discovery integration tests: fake agent answers, and "receipt -> worker ->
 * candidate" in one call. All texts are SYNTHETIC (no real receipts or people).
 */
final class DiscoveryFixtures {

    static final AgentInfo AGENT = new AgentInfo("openai/gpt-oss-120b", "discovery-prompt-v1", "discovery-agent-test", 42);

    static final String CANVA_RECEIPT = """
            Synthetic receipt — Canva
            Plan: Canva Pro (monthly)
            Total paid: 110.00 MAD
            Next renewal: 2026-12-21
            """;

    private DiscoveryFixtures() {
    }

    static ExtractedField f(String value, String quote) {
        return new ExtractedField(value, quote);
    }

    static Map<String, ExtractedField> canvaFields() {
        Map<String, ExtractedField> m = new LinkedHashMap<>();
        m.put("merchant", f("Canva", "Synthetic receipt — Canva"));
        m.put("plan", f("Canva Pro", "Plan: Canva Pro (monthly)"));
        m.put("amount", f("110.00", "Total paid: 110.00 MAD"));
        m.put("currency", f("MAD", "Total paid: 110.00 MAD"));
        m.put("billing_cycle", f("MONTHLY", "Canva Pro (monthly)"));
        m.put("renewal_date", f("2026-12-21", "Next renewal: 2026-12-21"));
        return m;
    }

    static ExtractionResponse completed(Map<String, ExtractedField> fields) {
        return new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req", ExtractionResponse.COMPLETED, fields, null, AGENT);
    }

    static ExtractionResponse abstained(String reason) {
        return new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req", ExtractionResponse.ABSTAINED, null, reason, AGENT);
    }

    /** Marks every waiting outbox event done, so a test only processes its OWN events. */
    static void drainOutbox(JdbcClient jdbc) {
        jdbc.sql("UPDATE outbox_events SET processed_at = now(), claim_token = NULL WHERE processed_at IS NULL").update();
    }

    /** Saves a receipt for the user, lets the worker run with the given agent answer, returns the evidence id. */
    static UUID receiptProcessed(ReceiptService receipts, DiscoveryWorker worker, DiscoveryClient mockClient,
            UUID user, String text, ExtractionResponse answer) {
        when(mockClient.extract(any())).thenReturn(answer);
        UUID evidenceId = receipts.receive(user, new ReceiptRequest("key-" + UUID.randomUUID(), text)).receipt().id();
        worker.processDue();
        return evidenceId;
    }

    static UUID candidateFor(JdbcClient jdbc, UUID evidenceId) {
        return jdbc.sql("SELECT id FROM discovery_candidates WHERE evidence_id = :e").param("e", evidenceId)
                .query(UUID.class).single();
    }
}
