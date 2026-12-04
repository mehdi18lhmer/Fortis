package com.fortis.chat;

import java.time.Clock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes conversations whose retention has passed (ARCHITECTURE.md §20 "chat: short retention").
 * Each new message moves retention_until to now + fortis.chat.retention. Runs only when
 * fortis.workers.enabled=true (SchedulingConfig). The agent_runs audit rows stay: they hold no text.
 */
@Component
public class ChatRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(ChatRetentionJob.class);

    private final ChatRepository chats;
    private final Clock clock;

    public ChatRetentionJob(ChatRepository chats, Clock clock) {
        this.chats = chats;
        this.clock = clock;
    }

    @Scheduled(cron = "${fortis.chat.retention-cron:0 30 3 * * *}", zone = "UTC")
    public int deleteExpired() {
        int deleted = chats.deleteExpired(clock.instant());
        if (deleted > 0) {
            log.info("chat retention: deleted {} expired sessions", deleted);
        }
        return deleted;
    }
}
