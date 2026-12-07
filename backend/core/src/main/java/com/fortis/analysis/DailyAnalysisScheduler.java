package com.fortis.analysis;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.common.outbox.OutboxEvent;

/**
 * STEP A — Once a day, asks for an analysis of every user who has a renewal coming up
 * (ARCHITECTURE.md §8.3, §20 "scheduled/worker processing first").
 *
 * Why daily? A reminder "1 day before the 21 Dec renewal" becomes due on 20 Dec, even if nothing
 * changed. Someone has to look again each day. This class does not analyze anything itself: it only
 * adds ANALYSIS_REQUESTED events, and AnalysisWorker does the work, with retries.
 *
 * The idempotency key contains the date ("analysis:daily:<user>:2026-12-20"), so if the scheduler
 * runs twice on the same day (two servers, a restart), the second run adds nothing.
 */
@Component
public class DailyAnalysisScheduler {

    private static final Logger log = LoggerFactory.getLogger(DailyAnalysisScheduler.class);

    private final JdbcClient jdbc;
    private final Workflows workflows;
    private final Clock clock;

    public DailyAnalysisScheduler(JdbcClient jdbc, Workflows workflows, Clock clock) {
        this.jdbc = jdbc;
        this.workflows = workflows;
        this.clock = clock;
    }

    @Scheduled(cron = "${fortis.analysis.daily-cron:0 0 5 * * *}", zone = "UTC")
    public void daily() {
        int added = enqueueForToday();
        log.info("daily analysis: {} users queued", added);
    }

    /**
     * Adds one ANALYSIS_REQUESTED event per user with an active subscription that has a renewal date
     * from yesterday onward (yesterday: a user far west of UTC may still be "yesterday").
     *
     * @return how many users were found
     */
    @Transactional
    public int enqueueForToday() {
        LocalDate todayUtc = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        List<UUID> userIds = jdbc.sql("""
                        SELECT DISTINCT s.user_id
                          FROM subscriptions s JOIN users u ON u.id = s.user_id
                         WHERE u.deleted_at IS NULL
                           AND s.state NOT IN ('CANCELLED_CONFIRMED', 'EXPIRED')
                           AND s.next_renewal IS NOT NULL
                           AND s.next_renewal >= :yesterday
                        """)
                .param("yesterday", todayUtc.minusDays(1))
                .query(UUID.class)
                .list();
        for (UUID userId : userIds) {
            workflows.start(Workflow.ANALYSIS, userId, userId, "DAILY", new OutboxEvent.New(
                    "analysis:daily:" + userId + ":" + todayUtc,
                    OutboxEvent.EventTypes.ANALYSIS_REQUESTED,
                    userId,
                    Map.of("userId", userId.toString(), "reason", "DAILY"), userId));
        }
        return userIds.size();
    }
}
