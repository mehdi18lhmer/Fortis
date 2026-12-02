package com.fortis.common;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on @Scheduled methods (DiscoveryWorker, AnalysisWorker, DailyAnalysisScheduler) — but
 * only when fortis.workers.enabled=true. Tests set it to false so background work never runs
 * by surprise in the middle of a test.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "fortis.workers.enabled", havingValue = "true")
public class SchedulingConfig {
}
