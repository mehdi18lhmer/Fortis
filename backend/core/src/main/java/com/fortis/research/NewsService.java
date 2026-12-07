package com.fortis.research;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.subscriptions.SubscriptionNotFoundException;

/**
 * Recent news about a subscription's provider (ARCHITECTURE.md §3.2 priority 4, ADR 0018).
 *
 *   view      what is known now: the articles Fortis found about the provider, published in the last
 *             {@code max-age} days, with their site and date.
 *   request   queues a NEWS_CHECK workflow unless one is queued or a check answered within {@code freshness}.
 *             News is shared by every user of a provider: a second user never triggers a second search. New checks
 *             are rate-limited per user. Only the provider name and the country are sent to the AI service.
 */
@Service
public class NewsService {

    static final int SHOWN = 8;

    private final NewsRepository news;
    private final ResearchRepository research;
    private final Workflows workflows;
    private final Clock clock;
    private final String country;
    private final Duration freshness;
    private final Duration maxAge;
    private final int maxRequestsPerHour;

    public NewsService(NewsRepository news, ResearchRepository research, Workflows workflows, Clock clock,
            @Value("${fortis.research.country:MA}") String country,
            @Value("${fortis.news.freshness:P3D}") Duration freshness,
            @Value("${fortis.news.max-age:P90D}") Duration maxAge,
            @Value("${fortis.news.max-requests-per-hour:5}") int maxRequestsPerHour) {
        this.news = news;
        this.research = research;
        this.workflows = workflows;
        this.clock = clock;
        this.country = country;
        this.freshness = freshness;
        this.maxAge = maxAge;
        this.maxRequestsPerHour = maxRequestsPerHour;
    }

    /** "netflix" for Netflix; empty when the name cannot be sent (same rules as the price check). */
    static Optional<String> key(String merchant) {
        if (merchant == null || !ResearchService.sendable(merchant)) {
            return Optional.empty();
        }
        String key = ResearchService.providerKey(merchant);
        return key.isEmpty() ? Optional.empty() : Optional.of(key);
    }

    @Transactional(readOnly = true)
    public NewsView view(UUID userId, UUID subscriptionId) {
        String merchant = research.subscription(userId, subscriptionId).orElseThrow(SubscriptionNotFoundException::new).merchant();
        return view(merchant);
    }

    @Transactional
    public NewsView request(UUID userId, UUID subscriptionId) {
        String merchant = research.subscription(userId, subscriptionId).orElseThrow(SubscriptionNotFoundException::new).merchant();
        Optional<String> key = key(merchant);
        if (key.isEmpty()) {
            return view(merchant);
        }
        Instant now = clock.instant();
        Optional<NewsRepository.Check> latest = news.latest(key.get(), country);
        boolean answeredRecently = latest.filter(c -> !c.queued() && !"FAILED".equals(c.status())
                && c.completedAt().plus(freshness).isAfter(now)).isPresent();
        if (latest.filter(NewsRepository.Check::queued).isPresent() || answeredRecently) {
            return view(merchant);
        }
        if (news.requestsSince(userId, now.minus(Duration.ofHours(1))) >= maxRequestsPerHour) {
            throw new NewsCheckRateLimitedException();
        }
        news.insertQueued(key.get(), merchant.strip(), country, userId, now).ifPresent(id -> start(id, userId, "USER"));
        return view(merchant);
    }

    /** Opens the NEWS_CHECK run and queues its job, in the caller's transaction. */
    void start(UUID checkId, UUID runUserId, String trigger) {
        workflows.start(Workflow.NEWS_CHECK, runUserId, checkId, trigger, new OutboxEvent.New("news-check:" + checkId,
                OutboxEvent.EventTypes.NEWS_CHECK_REQUESTED, checkId, Map.of("checkId", checkId.toString())));
    }

    private NewsView view(String merchant) {
        Optional<String> key = key(merchant);
        if (key.isEmpty()) {
            return new NewsView("NOT_SUPPORTED", merchant, country, null, java.util.List.of(), null);
        }
        Instant now = clock.instant();
        Optional<NewsRepository.Check> latest = news.latest(key.get(), country);
        Optional<NewsRepository.Check> answered = news.latestAnswered(key.get(), country);
        String status = latest.isEmpty() ? "NOT_CHECKED"
                : latest.get().queued() ? (news.waitingForQuota(latest.get().id()) ? "WAITING" : "CHECKING")
                : "FAILED".equals(latest.get().status()) ? "FAILED"
                : "DONE";
        var since = now.minus(maxAge).atOffset(ZoneOffset.UTC).toLocalDate();
        var items = news.recent(key.get(), country, since, SHOWN).stream()
                .map(i -> new NewsView.Item(i.title(), i.url(), i.sourceDomain(), i.official(), i.publishedOn().toString(),
                        i.topic(), i.quote()))
                .toList();
        return new NewsView(status, merchant, country, answered.map(NewsRepository.Check::completedAt).orElse(null), items,
                answered.map(NewsRepository.Check::sourcesVersion).orElse(null));
    }
}
