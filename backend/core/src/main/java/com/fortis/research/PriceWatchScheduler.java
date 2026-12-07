package com.fortis.research;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;

/**
 * The official price watch (ARCHITECTURE.md §1 "alert on price changes", §8.1; ADR 0016). Once a day it starts a
 * PRICE_CHECK workflow (trigger WATCH) for each provider someone subscribes to whose official prices were last read
 * more than {@code fortis.research.watch-interval} ago (default a week). The Research Agent does the lookup as
 * usual; PriceChangeNotifier then compares it with earlier checks.
 *
 * <p>Prices are public and shared: one lookup per provider and country, whoever subscribes. Only the provider name
 * and the country leave Fortis, never anything about a user. A watch lookup has no {@code requested_by}, so it never
 * uses up a user's own price-check limit. At most {@code fortis.research.watch-max-per-day} lookups are started a day
 * (the Research Agent runs on a free model tier), the longest-unchecked providers first. A provider the agent has
 * no official site for (NOT_SUPPORTED) is asked again only after the same interval. A check that found no verified
 * price for a provider that had some before is retried after a day (see {@link #waitAfter}).
 *
 * <p>Running it twice adds nothing: a provider with a queued check, or one read within the interval, is skipped, and
 * the database allows only one queued check per provider and country. The job key is the lookup's own id (as for a
 * user's check): a key made of the date would make the outbox drop the job of a second check that same day and leave
 * that lookup QUEUED forever, blocking every later check of the provider.
 */
@Component
public class PriceWatchScheduler {

    private static final Logger log = LoggerFactory.getLogger(PriceWatchScheduler.class);

    private final ResearchRepository repository;
    private final Workflows workflows;
    private final Clock clock;
    private final String country;
    private final Duration interval;
    private final Duration retryAfterEmpty;
    private final int maxPerDay;
    private final VatChecks vat;

    public PriceWatchScheduler(ResearchRepository repository, Workflows workflows, Clock clock, VatChecks vat,
            @Value("${fortis.research.country:MA}") String country,
            @Value("${fortis.research.watch-interval:P7D}") Duration interval,
            @Value("${fortis.research.no-findings-freshness:P1D}") Duration retryAfterEmpty,
            @Value("${fortis.research.watch-max-per-day:20}") int maxPerDay) {
        this.retryAfterEmpty = retryAfterEmpty;
        this.vat = vat;
        this.repository = repository;
        this.workflows = workflows;
        this.clock = clock;
        this.country = country;
        this.interval = interval;
        this.maxPerDay = maxPerDay;
    }

    @Scheduled(cron = "${fortis.research.watch-cron:0 30 4 * * *}", zone = "UTC")
    public void daily() {
        int started = watchNow();
        log.info("price watch: {} official price checks started", started);
    }

    /** @return how many lookups were started */
    @Transactional
    public int watchNow() {
        return watch(repository.watchedProviders());
    }

    private record Due(String key, ResearchRepository.WatchedProvider provider, Instant lastAnswered) {
    }

    /**
     * How long after an answer to look again. Normally the interval (a week). But when the last check found no
     * verified price for a provider that HAD verified prices before, it was most likely a bad search day (engines
     * refusing, the price page not found): waiting a week would hide a real change for a week, so it is retried after
     * {@code no-findings-freshness} (a day), like a user's check. Providers that never had a verified price stay
     * weekly, so they do not use up the daily Groq budget.
     */
    private Duration waitAfter(ResearchRepository.Lookup answer, String key) {
        boolean empty = !"NOT_SUPPORTED".equals(answer.status()) && answer.verifiedCount() == 0;
        return empty && !repository.previousVerified(key, country, answer.id(), 1).isEmpty() ? retryAfterEmpty : interval;
    }

    /** Starts the checks that are due among {@code providers}. @return how many were started */
    @Transactional
    public int watch(java.util.List<ResearchRepository.WatchedProvider> providers) {
        Instant now = clock.instant();
        java.util.Map<String, Due> due = new java.util.LinkedHashMap<>();
        for (ResearchRepository.WatchedProvider provider : providers) {
            String key = ResearchService.providerKey(provider.merchant());
            if (key.isEmpty() || !ResearchService.sendable(provider.merchant()) || due.containsKey(key)) {
                continue;
            }
            Optional<ResearchRepository.Lookup> latest = repository.latest(key, country);
            if (latest.filter(ResearchRepository.Lookup::queued).isPresent()) {
                continue; // a check is already on its way
            }
            Optional<ResearchRepository.Lookup> answered = repository.latestAnswered(key, country);
            if (answered.filter(l -> l.completedAt().plus(waitAfter(l, key)).isAfter(now)).isPresent()) {
                continue; // read recently enough
            }
            due.put(key, new Due(key, provider, answered.map(ResearchRepository.Lookup::completedAt).orElse(Instant.EPOCH)));
        }
        var chosen = due.values().stream()
                .sorted(java.util.Comparator.comparing(Due::lastAnswered).thenComparing(Due::key))
                .limit(Math.max(0, maxPerDay))
                .toList();
        int started = 0;
        for (Due d : chosen) {
            Optional<java.util.UUID> id = repository.insertQueued(d.key(), d.provider().merchant().strip(), country, null, now);
            if (id.isEmpty()) {
                continue;
            }
            workflows.start(Workflow.PRICE_CHECK, d.provider().userId(), id.get(), "WATCH", new OutboxEvent.New(
                    "research-lookup:" + id.get(),
                    OutboxEvent.EventTypes.RESEARCH_LOOKUP_REQUESTED, id.get(),
                    Map.of("lookupId", id.get().toString(), "reason", "WATCH")));
            started++;
        }
        if (!providers.isEmpty() && vat.startIfDue(providers.get(0).userId(), "WATCH").isPresent()) {
            started++; // the country's VAT rate, when due (monthly; ADR 0017). Not counted in the daily cap.
        }
        return started;
    }
}
