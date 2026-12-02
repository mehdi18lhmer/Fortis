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
