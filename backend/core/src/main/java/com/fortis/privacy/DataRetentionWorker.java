package com.fortis.privacy;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Enforces retention deadlines in restartable, bounded transactions. */
@Component
public class DataRetentionWorker {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionWorker.class);
    private static final int BATCH_SIZE = 500;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransactionTemplate transactions;

    public DataRetentionWorker(JdbcClient jdbc, Clock clock, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelayString = "${fortis.retention.cleanup-interval:PT1H}")
    public void purgeExpiredContent() {
        OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
        int evidence = drain(() -> transactions.execute(status -> jdbc.sql("""
                WITH batch AS (
                    SELECT user_id, evidence_id FROM evidence_texts
                     WHERE retention_until <= :now
                     ORDER BY retention_until, evidence_id LIMIT :limit FOR UPDATE SKIP LOCKED
                ), removed AS (
                    DELETE FROM evidence_texts t USING batch b
                     WHERE t.user_id=b.user_id AND t.evidence_id=b.evidence_id
                     RETURNING t.user_id, t.evidence_id
                )
                , redacted AS (
                    UPDATE evidence e SET status='REDACTED'
                      FROM removed r
                     WHERE e.user_id=r.user_id AND e.id=r.evidence_id
                       AND NOT EXISTS (SELECT 1 FROM evidence_texts live
                                        WHERE live.user_id=e.user_id AND live.evidence_id=e.id
                                          AND NOT EXISTS (SELECT 1 FROM batch b
                                                           WHERE b.user_id=live.user_id AND b.evidence_id=live.evidence_id))
                       AND e.status <> 'REDACTED'
                    RETURNING e.id
                )
                SELECT count(*) FROM removed
                """).param("now", now).param("limit", BATCH_SIZE).query(Integer.class).single()));
        int chats = drain(() -> transactions.execute(status -> jdbc.sql("""
                WITH batch AS (
                    SELECT user_id, message_id FROM chat_message_contents
                     WHERE retention_until <= :now
                     ORDER BY retention_until, message_id LIMIT :limit FOR UPDATE SKIP LOCKED
                ), cleared AS (
                    UPDATE chat_messages m SET content=NULL, content_ref=NULL, content_purged_at=:now
                      FROM batch b
                     WHERE m.user_id=b.user_id AND m.id=b.message_id
                    RETURNING m.user_id, m.id
                )
                DELETE FROM chat_message_contents c USING cleared x
                 WHERE c.user_id=x.user_id AND c.message_id=x.id
                """).param("now", now).param("limit", BATCH_SIZE).update()));
        int sessions = drain(() -> transactions.execute(status -> jdbc.sql("""
                WITH batch AS (
                    SELECT user_id, id FROM chat_sessions WHERE retention_until <= :now
                     ORDER BY retention_until, id LIMIT :limit FOR UPDATE SKIP LOCKED
                )
                DELETE FROM chat_sessions s USING batch b
                 WHERE s.user_id=b.user_id AND s.id=b.id
                """).param("now", now).param("limit", BATCH_SIZE).update()));
        if (evidence + chats + sessions > 0) {
            log.info("retention cleanup redactedEvidence={} deletedChatContents={} deletedChatSessions={}", evidence, chats, sessions);
        }
    }

    private static int drain(java.util.function.IntSupplier batch) {
        int total = 0;
        int count;
        do {
            count = batch.getAsInt();
            total += count;
        } while (count == BATCH_SIZE);
        return total;
    }
}
