package com.fortis.orchestration;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes finished workflow runs after {@code fortis.workflows.retention} (default 30 days, a §20
 * temporary default like chat). Runs still waiting for the user are kept. Runs are also deleted with
 * their user (ON DELETE CASCADE).
 */
@Component
public class WorkflowRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(WorkflowRetentionJob.class);

    private final WorkflowRepository repository;
    private final Clock clock;
    private final Duration retention;

    public WorkflowRetentionJob(WorkflowRepository repository, Clock clock,
            @Value("${fortis.workflows.retention:P30D}") Duration retention) {
        this.repository = repository;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(cron = "${fortis.workflows.retention-cron:0 45 3 * * *}", zone = "UTC")
    public int deleteOld() {
        int deleted = repository.deleteFinishedBefore(clock.instant().minus(retention));
        if (deleted > 0) {
            log.info("workflow retention deleted {} finished runs", deleted);
        }
        return deleted;
    }
}
