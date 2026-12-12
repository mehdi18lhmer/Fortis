package com.fortis.common.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Removes only terminal outbox work after its configured operational retention window. */
@Component
public class OutboxRetentionWorker {
    private final JdbcOutbox outbox;
    private final Clock clock;
    private final Duration retention;
    private final int batchSize;

    public OutboxRetentionWorker(JdbcOutbox outbox, Clock clock,
            @Value("${fortis.outbox.retention:P30D}") Duration retention,
            @Value("${fortis.outbox.cleanup-batch-size:500}") int batchSize) {
        if (retention.isNegative() || retention.isZero() || batchSize < 1) {
            throw new IllegalArgumentException("Outbox retention and cleanup batch size must be positive");
        }
        this.outbox = outbox;
        this.clock = clock;
        this.retention = retention;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${fortis.outbox.cleanup-interval:PT1H}")
    @Transactional
    public int purge() {
        OffsetDateTime cutoff = clock.instant().minus(retention).atOffset(ZoneOffset.UTC);
        return outbox.purgeProcessedBefore(cutoff, batchSize);
    }
}
