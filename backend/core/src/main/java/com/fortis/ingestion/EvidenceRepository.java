package com.fortis.ingestion;

import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Small evidence operations used AFTER intake, by the Discovery worker (step 3) and by the
 * confirm flow (step 4). Every method takes the owner's user id: there is no way to read or
 * change another user's evidence through this class.
 */
@Repository
public class EvidenceRepository {

    private final JdbcClient jdbc;

    public EvidenceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The raw receipt text, or empty if it no longer exists (deleted at retention / on request)
     * or if the evidence is not this user's.
     */
    /** The evidence's source_type (PASTED_TEXT, EMAIL_RECEIPT, …), or empty if not this user's. */
    public Optional<String> findSourceType(UUID userId, UUID evidenceId) {
        return jdbc.sql("SELECT source_type FROM evidence WHERE user_id = :u AND id = :id")
                .param("u", userId).param("id", evidenceId).query(String.class).optional();
    }

    public Optional<String> findConnectionProvider(UUID userId, UUID evidenceId) {
        return jdbc.sql("""
                        SELECT c.provider FROM evidence e
                        JOIN connections c ON c.user_id = e.user_id AND c.id = e.connection_id
                        WHERE e.user_id = :u AND e.id = :id
                        """)
                .param("u", userId).param("id", evidenceId).query(String.class).optional();
    }

    /** For an email receipt: records what Discovery made of it on its message ref (no-op otherwise). */
    public void markMessageOutcome(UUID userId, UUID evidenceId, String outcome) {
        jdbc.sql("""
                        UPDATE email_message_refs SET outcome = :o, processed_at = now()
                         WHERE user_id = :u AND evidence_id = :e""")
                .param("o", outcome).param("u", userId).param("e", evidenceId).update();
    }

    public Optional<String> findText(UUID userId, UUID evidenceId) {
        return jdbc.sql("SELECT text FROM evidence_texts WHERE evidence_id = :id AND user_id = :userId")
                .param("id", evidenceId)
                .param("userId", userId)
                .query(String.class)
                .optional();
    }

    /** Moves the evidence to a new status (RECEIVED -> EXTRACTED / NEEDS_REVIEW / INVALID). */
    public void markStatus(UUID userId, UUID evidenceId, ReceiptStatus status, String extractionVersion) {
        jdbc.sql("""
                        UPDATE evidence
                           SET status = :status,
                               extraction_version = COALESCE(:version, extraction_version),
                               event_type = CASE WHEN :status = 'EXTRACTED' THEN 'SUBSCRIPTION_CLAIM' ELSE event_type END
                         WHERE id = :id AND user_id = :userId
                        """)
                .param("status", status.name())
                .param("version", extractionVersion)
                .param("id", evidenceId)
                .param("userId", userId)
                .update();
    }

    /** Step 4: after the user confirms, the evidence points to the subscription it supports. */
    public void linkSubscription(UUID userId, UUID evidenceId, UUID subscriptionId) {
        jdbc.sql("UPDATE evidence SET subscription_id = :subscriptionId WHERE id = :id AND user_id = :userId")
                .param("subscriptionId", subscriptionId)
                .param("id", evidenceId)
                .param("userId", userId)
                .update();
    }
}
