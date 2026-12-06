package com.fortis.privacy;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Enforces database retention deadlines while keeping non-content audit rows where permitted. */
@Component
public class DataRetentionWorker {

    private static final Logger log = LoggerFactory.getLogger(DataRetentionWorker.class);

    private final JdbcClient jdbc;
    private final Clock clock;

    public DataRetentionWorker(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${fortis.retention.cleanup-interval:PT1H}")
    @Transactional
    public void purgeExpiredContent() {
        OffsetDateTime now = clock.instant().atOffset(ZoneOffset.UTC);
        int redacted = jdbc.sql("""
                        UPDATE evidence e SET status = 'REDACTED'
                          FROM evidence_texts t
                         WHERE t.user_id = e.user_id AND t.evidence_id = e.id
                           AND t.retention_until <= :now AND e.status <> 'REDACTED'
                        """)
                .param("now", now)
                .update();
        int receiptTexts = jdbc.sql("DELETE FROM evidence_texts WHERE retention_until <= :now")
                .param("now", now)
                .update();
        jdbc.sql("""
                        UPDATE chat_messages m SET content_ref = NULL, content_purged_at = :now
                          FROM chat_message_contents c
                         WHERE c.user_id = m.user_id AND c.message_id = m.id
                           AND c.retention_until <= :now
                        """)
                .param("now", now)
                .update();
        int chatContents = jdbc.sql("DELETE FROM chat_message_contents WHERE retention_until <= :now")
                .param("now", now)
                .update();
        int chats = jdbc.sql("DELETE FROM chat_sessions WHERE retention_until <= :now")
                .param("now", now)
                .update();
        if (receiptTexts > 0 || chatContents > 0 || chats > 0) {
            log.info("retention cleanup redactedReceipts={} deletedReceiptTexts={} deletedChatContents={} deletedChatSessions={}",
                    redacted, receiptTexts, chatContents, chats);
        }
    }
}
