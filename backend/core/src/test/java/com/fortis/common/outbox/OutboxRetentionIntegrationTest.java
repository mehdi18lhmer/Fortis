package com.fortis.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

@IntegrationTest
class OutboxRetentionIntegrationTest {
    @Autowired JdbcClient jdbc;
    @Autowired JdbcOutbox outbox;
    @Autowired Clock clock;

    @Test
    void purgesOnlyOldTerminalRowsAndPreservesPendingRows() {
        UUID user = TestUsers.create(jdbc);
        String terminalKey = "cleanup-terminal:" + UUID.randomUUID();
        String pendingKey = "cleanup-pending:" + UUID.randomUUID();
        outbox.add(new OutboxEvent.New(terminalKey, "TEST_TERMINAL", user, Map.of("userId", user.toString()), user));
        outbox.add(new OutboxEvent.New(pendingKey, "TEST_PENDING", user, Map.of("userId", user.toString()), user));
        jdbc.sql("UPDATE outbox_events SET created_at=now()-interval '60 days',processed_at=now()-interval '60 days' WHERE idempotency_key=:key")
                .param("key", terminalKey).update();
        jdbc.sql("UPDATE outbox_events SET created_at=now()-interval '60 days',available_at=now()+interval '1 day' WHERE idempotency_key=:key")
                .param("key", pendingKey).update();

        OutboxRetentionWorker cleanup = new OutboxRetentionWorker(outbox, clock, Duration.ofDays(30), 10);
        assertThat(cleanup.purge()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key=:key")
                .param("key", terminalKey).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT processed_at FROM outbox_events WHERE idempotency_key=:key")
                .param("key", pendingKey).query(java.time.OffsetDateTime.class).optional()).isEmpty();
    }
}
