package com.fortis.voice;

import java.time.Clock;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes voice calls a day after they expired (ADR 0010). A row holds only ids, a token hash and times, and
 * is kept that long so the hourly call limit still counts recent calls. Runs only when fortis.workers.enabled=true.
 */
@Component
public class VoiceCallCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(VoiceCallCleanupJob.class);
    static final Duration KEEP_AFTER_EXPIRY = Duration.ofDays(1);

    private final VoiceRepository calls;
    private final Clock clock;

    public VoiceCallCleanupJob(VoiceRepository calls, Clock clock) {
        this.calls = calls;
        this.clock = clock;
    }

    @Scheduled(cron = "${fortis.voice.cleanup-cron:0 45 3 * * *}", zone = "UTC")
    public int deleteOld() {
        int deleted = calls.deleteExpiredBefore(clock.instant().minus(KEEP_AFTER_EXPIRY));
        if (deleted > 0) {
            log.info("voice: deleted {} old voice calls", deleted);
        }
        return deleted;
    }
}
