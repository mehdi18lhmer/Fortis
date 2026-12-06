package com.fortis.ingestion;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * STEP 1 — The PostgreSQL version of ReceiptRepository. It replaces InMemoryReceiptRepository.
 *
 * A receipt is stored in TWO tables (database/migrations/V1__core_tables.sql):
 *   evidence        one row per receipt: owner, key, fingerprint, status, times. Kept for audit.
 *   evidence_texts  the raw text, in its own table so it can be DELETED at retention_until (or
 *                   when the user asks) while the evidence row stays. (ARCHITECTURE.md §13)
 *
 * @Repository marks this as a storage bean. Because it is now the ONLY class that implements
 * ReceiptRepository as a bean, Spring gives it to ReceiptService automatically.
 */
@Repository
public class JdbcReceiptRepository implements ReceiptRepository {

    private final JdbcClient jdbc;

    /** How long the raw receipt text is kept. TEMPORARY default (ARCHITECTURE.md §20): 90 days. */
    private final Duration textRetention;

    public JdbcReceiptRepository(JdbcClient jdbc,
            @Value("${fortis.evidence.text-retention:P90D}") Duration textRetention) {
        this.jdbc = jdbc;
        this.textRetention = textRetention;
    }

    @Override
    @Transactional
    public Receipt saveIfAbsent(Receipt receipt, String text) {
        return saveIfAbsent(receipt, text, "PASTED_TEXT", "app_paste");
    }

    @Override
    @Transactional
    public Receipt saveIfAbsent(Receipt receipt, String text, String sourceType, String channel) {
        int inserted = jdbc.sql("""
                        INSERT INTO evidence (id, user_id, source_type, idempotency_key, content_sha256,
                                              event_type, status, captured_at, evidence_ref, provenance)
                        VALUES (:id, :userId, :sourceType, :key, :sha256, 'OTHER', :status,
                                :capturedAt, :ref, jsonb_build_object('channel', :channel))
                        ON CONFLICT (user_id, idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING
                        """)
                .param("id", receipt.id())
                .param("userId", receipt.userId())
                .param("sourceType", sourceType)
                .param("channel", channel)
                .param("key", receipt.idempotencyKey())
                .param("sha256", receipt.contentSha256())
                .param("status", receipt.status().name())
                .param("capturedAt", receipt.receivedAt().atOffset(ZoneOffset.UTC))
                .param("ref", "evidence_texts:" + receipt.id())
                .update();
        if (inserted == 0) {
            return jdbc.sql("""
                            SELECT id, user_id, idempotency_key, content_sha256, status, captured_at
                              FROM evidence
                             WHERE user_id = :userId AND idempotency_key = :key
                            """)
                    .param("userId", receipt.userId())
                    .param("key", receipt.idempotencyKey())
                    .query(this::mapRow)
                    .single();
        }
        jdbc.sql("""
                        INSERT INTO evidence_texts (evidence_id, user_id, text, retention_until)
                        VALUES (:id, :userId, :text, :retentionUntil)
                        """)
                .param("id", receipt.id())
                .param("userId", receipt.userId())
                .param("text", text)
                .param("retentionUntil", retentionUntil(receipt))
                .update();
        return receipt;
    }

    @Override
    public Optional<Receipt> findById(UUID userId, UUID id) {
        // "AND user_id = :userId" is the ownership check: another user's id simply finds nothing.
        return jdbc.sql("""
                        SELECT id, user_id, idempotency_key, content_sha256, status, captured_at
                          FROM evidence
                         WHERE id = :id AND user_id = :userId
                           AND source_type IN ('PASTED_TEXT', 'EMAIL_FORWARDING')
                        """)
                .param("id", id)
                .param("userId", userId)
                .query(this::mapRow)
                .optional();
    }

    /** Turns one database row into a Receipt (a "row mapper"). */
    private Receipt mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new Receipt(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("content_sha256"),
                ReceiptStatus.valueOf(rs.getString("status")),
                rs.getObject("captured_at", java.time.OffsetDateTime.class).toInstant());
    }

    /** Helper for step 2 of the TODO: the date the raw text must be deleted. */
    private java.time.OffsetDateTime retentionUntil(Receipt receipt) {
        return receipt.receivedAt().plus(textRetention).atOffset(ZoneOffset.UTC);
    }
}
