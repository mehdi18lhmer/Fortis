package com.fortis.research;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.JobReports;

/**
 * Runs queued news checks (NEWS_CHECK_REQUESTED, the NEWS_LOOKUP step of a NEWS_CHECK workflow; ADR 0018): calls the
 * AI service outside any transaction, then stores the articles, the check's result and an agent_runs audit row
 * together. Same retry rules as {@link ResearchWorker}: unreachable / busy -> retry with backoff; a refused request
 * (422) or MAX_ATTEMPTS -> FAILED.
 *
 * <p>The AI service already checked every article; the backend checks the shape again ({@link #storable}) so one odd
 * item is skipped instead of failing the whole check on a database constraint.
 */
@Component
public class NewsWorker {

    private static final Logger log = LoggerFactory.getLogger(NewsWorker.class);

    static final int BATCH = 2;
    static final int MAX_ATTEMPTS = 3;
    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration FIRST_BACKOFF = Duration.ofMinutes(1);
    static final Set<String> TOPICS = Set.of("PRICE", "PLANS", "FEATURES", "ACCOUNT_SHARING", "AVAILABILITY",
            "OUTAGE_OR_SECURITY", "OTHER");

    private final JdbcOutbox outbox;
    private final JobReports reports;
    private final ResearchClient client;
    private final NewsRepository news;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration maxAge;

    public NewsWorker(JdbcOutbox outbox, JobReports reports, ResearchClient client, NewsRepository news,
            TransactionTemplate transaction, Clock clock, @Value("${fortis.news.max-age:P90D}") Duration maxAge) {
        this.outbox = outbox;
        this.reports = reports;
        this.client = client;
        this.news = news;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAge = maxAge;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.NEWS_CHECK_REQUESTED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        reports.started(event);
        UUID checkId;
        try {
            checkId = UUID.fromString(String.valueOf(event.payload().get("checkId")));
        } catch (IllegalArgumentException e) {
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.failed(event, "BAD_PAYLOAD");
            return;
        }
        var check = news.find(checkId).filter(NewsRepository.Check::queued);
        if (check.isEmpty()) {
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.succeeded(event, "ALREADY_DONE");
            return;
        }
        NewsResponse response;
        try {
            response = client.news(new NewsRequest(LookupRequest.SCHEMA_VERSION, checkId.toString(),
                    check.get().providerName(), check.get().country()));
        } catch (AiServiceException e) {
            boolean refused = "AI_HTTP_422".equals(e.code());
            Duration quota = ResearchWorker.quotaWait(e);
            JdbcOutbox.FailureResult failure;
            if (refused) {
                Boolean committed = transaction.execute(tx -> {
                    if (!outbox.markProcessed(event)) {
                        return false;
                    }
                    news.finish(checkId, "FAILED", 0, null, e.code(), clock.instant());
                    return true;
                });
                if (!Boolean.TRUE.equals(committed)) {
                    return;
                }
                failure = JdbcOutbox.FailureResult.GAVE_UP;
            } else {
                failure = ResearchWorker.retryLater(outbox, event, e.code(), MAX_ATTEMPTS, FIRST_BACKOFF, quota, clock);
                if (failure == JdbcOutbox.FailureResult.CLAIM_LOST) {
                    return;
                }
            }
            boolean gaveUp = failure == JdbcOutbox.FailureResult.GAVE_UP;
            if (gaveUp && !refused) {
                transaction.executeWithoutResult(tx -> {
                    news.finish(checkId, "FAILED", 0, null, e.code(), clock.instant());
                });
            }
            reports.attemptFailed(event, e.code(), gaveUp);
            if (!quota.isZero() && !gaveUp) {
                log.warn("news check={} waits {} for the model's daily limit (not counted as an attempt)", checkId, quota);
            } else {
                log.warn("news check={} attempt {} failed with {}{}", checkId, event.retryCount() + 1, e.code(),
                        gaveUp ? " (gave up)" : "");
            }
            return;
        }
        store(event, check.get(), response);
    }

    private void store(OutboxEvent event, NewsRepository.Check check, NewsResponse response) {
        Instant now = clock.instant();
        LocalDate today = now.atOffset(ZoneOffset.UTC).toLocalDate();
        LocalDate oldest = now.minus(maxAge).atOffset(ZoneOffset.UTC).toLocalDate();
        int[] stored = {0};
        int[] skipped = {0};
        Boolean committed = transaction.execute(tx -> {
            if (!outbox.markProcessed(event)) {
                return false;
            }
            for (NewsResponse.Item item : response.items()) {
                LocalDate published = storable(item, oldest, today);
                if (published == null) {
                    skipped[0]++;
                } else if (news.insertItem(check, normalized(item), published, now)) {
                    stored[0]++;
                }
            }
            news.finish(check.id(), stored[0] > 0 ? "COMPLETED" : "NO_FINDINGS", stored[0], response.sourcesVersion(), null, now);
            if (response.agent() != null) {
                news.insertAgentRun(check.id(), response.agent(), response.searches(), "SUCCEEDED");
            }
            return true;
        });
        if (!Boolean.TRUE.equals(committed)) {
            return;
        }
        String status = stored[0] > 0 ? "COMPLETED" : "NO_FINDINGS";
        reports.succeeded(event, status);
        log.info("news check={} provider={} status={} items={} skipped={}", check.id(), check.provider(), status, stored[0],
                skipped[0]);
    }

    private static NewsResponse.Item normalized(NewsResponse.Item item) {
        return new NewsResponse.Item(item.title().strip(), item.url(), item.sourceDomain().toLowerCase(Locale.ROOT),
                item.official(), item.publishedOn(), TOPICS.contains(item.topic()) ? item.topic() : "OTHER", item.quote().strip());
    }

    /** The publication date when the item can be stored and shown, else null. */
    static LocalDate storable(NewsResponse.Item item, LocalDate oldest, LocalDate today) {
        if (item == null || item.title() == null || item.url() == null || item.sourceDomain() == null
                || item.quote() == null || item.publishedOn() == null) {
            return null;
        }
        int title = item.title().strip().length();
        int quote = item.quote().strip().length();
        if (title < 1 || title > 300 || quote < 1 || quote > 300 || item.url().length() > 2000) {
            return null;
        }
        try {
            URI uri = new URI(item.url());
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                    || !uri.getHost().equalsIgnoreCase(item.sourceDomain())) {
                return null; // the site shown must be the link's own site
            }
            LocalDate published = LocalDate.parse(item.publishedOn());
            return published.isBefore(oldest) || published.isAfter(today.plusDays(1)) ? null : published;
        } catch (java.net.URISyntaxException | DateTimeParseException e) {
            return null;
        }
    }
}
