package com.fortis.common.outbox;

import java.util.Map;
import java.util.UUID;

/**
 * One claimed row of the outbox_events table (database/migrations V6, V8 and V23): "some work to do later".
 *
 * @param id              server id of the row
 * @param idempotencyKey  stable key chosen by the producer; the table refuses a second row with
 *                        the same key, so producing the same event twice is harmless
 * @param eventType       what happened, e.g. EVIDENCE_RECEIVED (see EventTypes)
 * @param aggregateId     the main thing the event is about, e.g. the evidence id
 * @param payload         small JSON object with the ids the worker needs — NEVER raw receipt text
 * @param payloadVersion  version of the payload shape, so old rows can still be read after a change
 * @param claimToken      unique token for this worker's current lease
 * @param retryCount      how many times processing already failed
 */
public record OutboxEvent(
        UUID id,
        String idempotencyKey,
        String eventType,
        UUID aggregateId,
        Map<String, Object> payload,
        int payloadVersion,
        UUID claimToken,
        int retryCount) {

    /** Event type names, in one place so a typo cannot create a new, never-processed type. */
    public static final class EventTypes {
        /** A receipt was saved; the Discovery worker should extract it (ARCHITECTURE.md §5 EvidenceReceived). */
        public static final String EVIDENCE_RECEIVED = "EVIDENCE_RECEIVED";
        /** Run the deterministic analysis for one user (after a confirm, or the daily check). */
        public static final String ANALYSIS_REQUESTED = "ANALYSIS_REQUESTED";
        /** A due reminder is delivered by notifications/ReminderDeliveryWorker after checking reminder state. */
        public static final String REMINDER_DUE = "REMINDER_DUE";
        /** Scan a Gmail connection for billing emails (connections/GmailScanWorker). */
        public static final String GMAIL_SCAN_REQUESTED = "GMAIL_SCAN_REQUESTED";
        /** Look up official plan prices for one provider and country (research/ResearchWorker). */
        public static final String RESEARCH_LOOKUP_REQUESTED = "RESEARCH_LOOKUP_REQUESTED";
        /** Look up recent news about one provider (research/NewsWorker, ADR 0018). */
        public static final String NEWS_CHECK_REQUESTED = "NEWS_CHECK_REQUESTED";

        /** Scan an Outlook connection for billing emails after an explicit user request. */
        public static final String OUTLOOK_SCAN_REQUESTED = "OUTLOOK_SCAN_REQUESTED";

        private EventTypes() {
        }
    }

    /** What a producer passes to Outbox.add(): the row before the database gives it an id. */
    public record New(String idempotencyKey, String eventType, UUID aggregateId, Map<String, Object> payload, UUID userId) {
        public New(String key, String type, UUID aggregate, Map<String,Object> payload) {
            this(key,type,aggregate,payload,owner(payload));
        }
        private static UUID owner(Map<String,Object> payload) {
            Object raw=payload.getOrDefault("userId",payload.get("user_id"));
            return raw==null?null:UUID.fromString(raw.toString());
        }
    }
}
