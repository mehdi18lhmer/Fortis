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

    /**
     * TODO (you) — STEP 1: save the receipt in PostgreSQL, atomically, one receipt per (user, key).
     *
     * The in-memory version used map.putIfAbsent(). In SQL the atomic "insert if absent" is:
     *
     *     INSERT INTO evidence (...) VALUES (...)
     *     ON CONFLICT (user_id, idempotency_key) WHERE idempotency_key IS NOT NULL DO NOTHING
     *
     * The "WHERE idempotency_key IS NOT NULL" part must be there because the unique index
     * evidence_idempotency_key_unique_idx is a PARTIAL index with that same condition.
     *
     * Plan:
     *   1. INSERT the evidence row with ON CONFLICT DO NOTHING. Use .update(): it returns how many
     *      rows were inserted — 1 = ours was saved, 0 = the key was already used by this user.
     *      Columns and values:
     *        id = receipt.id()                 user_id = receipt.userId()
     *        source_type = 'PASTED_TEXT'       idempotency_key = receipt.idempotencyKey()
     *        content_sha256 = receipt.contentSha256()
     *        event_type = 'OTHER'              (we do not know yet what kind of receipt it is)
     *        status = receipt.status().name()
     *        captured_at = receipt.receivedAt().atOffset(ZoneOffset.UTC)
     *        evidence_ref = "evidence_texts:" + receipt.id()   (where the protected text lives)
     *        provenance = CAST('{"channel":"app_paste"}' AS jsonb)
     *   2. If 1 row was inserted: INSERT INTO evidence_texts (evidence_id, user_id, text,
     *      retention_until) with retention_until = receivedAt + textRetention. Return receipt.
     *   3. If 0 rows: return the receipt that already exists — a SELECT on evidence
     *      WHERE user_id = ... AND idempotency_key = ... mapped with this::mapRow, then .single().
     *
     * Why is this safe when two requests arrive together? PostgreSQL makes the second INSERT WAIT
     * until the first one's transaction commits, then the second sees the conflict and does
     * nothing (0 rows). Its SELECT then finds the first receipt. Exactly one is created.
     *
     * @Transactional: both INSERTs commit together or not at all — never an evidence row without
     * its text. (ReceiptService also opens a transaction; this one simply joins it.)
     *
     * Test it with: ./mvnw test -Dtest=JdbcReceiptRepositoryTest
     */
    @Override
    @Transactional
    public Receipt saveIfAbsent(Receipt receipt, String text) {
        throw new UnsupportedOperationException("TODO step 1: implement JdbcReceiptRepository.saveIfAbsent");
    }

    @Override
    public Optional<Receipt> findById(UUID userId, UUID id) {
        // "AND user_id = :userId" is the ownership check: another user's id simply finds nothing.
        return jdbc.sql("""
                        SELECT id, user_id, idempotency_key, content_sha256, status, captured_at
                          FROM evidence
                         WHERE id = :id AND user_id = :userId AND source_type = 'PASTED_TEXT'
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
