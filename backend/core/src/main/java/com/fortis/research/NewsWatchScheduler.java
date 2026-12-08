package com.fortis.research;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The daily news watch (ADR 0018). Once a day it starts a NEWS_CHECK workflow (trigger WATCH) for each provider someone
 * subscribes to whose news was last checked more than {@code fortis.news.watch-interval} ago (default a week), the
 * longest-unchecked first, at most {@code fortis.news.watch-max-per-day} (the Research Agent runs on a free model
 * tier, shared with the price watch). News is shared: one check per provider and country, whoever subscribes, and only
 * the provider name and the country leave Fortis. A watch check has no {@code requested_by}, so it never uses up a
 * user's own limit. It also removes checks older than {@code fortis.news.keep-for} (their articles are no longer shown).
 *
 * <p>Running it twice adds nothing: a provider with a queued check, or one checked within the interval, is skipped, and
 * the database allows only one queued check per provider and country.
 */
@Component
public class NewsWatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(NewsWatchScheduler.class);

    private final NewsRepository news;
    private final ResearchRepository research;
    private final NewsService service;
    private final Clock clock;
    private final String country;
    private final Duration interval;
    private final Duration keepFor;
    private final int maxPerDay;

    public NewsWatchScheduler(NewsRepository news, ResearchRepository research, NewsService service, Clock clock,
            @Value("${fortis.research.country:MA}") String country,
            @Value("${fortis.news.watch-interval:P7D}") Duration interval,
            @Value("${fortis.news.keep-for:P180D}") Duration keepFor,
            @Value("${fortis.news.watch-max-per-day:5}") int maxPerDay) {
        this.news = news;
        this.research = research;
        this.service = service;
        this.clock = clock;
        this.country = country;
        this.interval = interval;
        this.keepFor = keepFor;
        this.maxPerDay = maxPerDay;
    }

    @Scheduled(cron = "${fortis.news.watch-cron:0 0 5 * * *}", zone = "UTC")
    public void daily() {
        int removed = news.deleteFinishedBefore(clock.instant().minus(keepFor));
        int started = watchNow();
        log.info("news watch: {} news checks started, {} old checks removed", started, removed);
    }

    @Transactional
    public int watchNow() {
        return watch(research.watchedProviders());
    }

    private record Due(String key, ResearchRepository.WatchedProvider provider, Instant lastAnswered) {
    }

    /** Starts the checks that are due among {@code providers}. @return how many were started */
    @Transactional
    public int watch(List<ResearchRepository.WatchedProvider> providers) {
        Instant now = clock.instant();
        Map<String, Due> due = new LinkedHashMap<>();
        for (ResearchRepository.WatchedProvider provider : providers) {
            Optional<String> key = NewsService.key(provider.merchant());
            if (key.isEmpty() || due.containsKey(key.get())) {
                continue;
            }
            if (news.latest(key.get(), country).filter(NewsRepository.Check::queued).isPresent()) {
                continue; // a check is already on its way
            }
            Optional<NewsRepository.Check> answered = news.latestAnswered(key.get(), country);
            if (answered.filter(c -> c.completedAt().plus(interval).isAfter(now)).isPresent()) {
                continue; // checked recently enough
            }
            due.put(key.get(), new Due(key.get(), provider,
                    answered.map(NewsRepository.Check::completedAt).orElse(Instant.EPOCH)));
        }
        int started = 0;
        for (Due d : due.values().stream().sorted(Comparator.comparing(Due::lastAnswered).thenComparing(Due::key))
                .limit(Math.max(0, maxPerDay)).toList()) {
            Optional<UUID> id = news.insertQueued(d.key(), d.provider().merchant().strip(), country, null, now);
            if (id.isPresent()) {
                service.start(id.get(), d.provider().userId(), "WATCH");
                started++;
            }
        }
        return started;
    }
}
