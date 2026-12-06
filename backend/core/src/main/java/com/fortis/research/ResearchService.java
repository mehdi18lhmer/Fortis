package com.fortis.research;

import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.subscriptions.SubscriptionNotFoundException;

/**
 * The official price check of a subscription (ARCHITECTURE.md §3.2, §8.1; ADR 0007).
 *
 *   view      what is known now: the latest lookup for the subscription's provider in the billing
 *             country, its VERIFIED prices (never a snippet price), and the deterministic comparison.
 *   request   queues a lookup unless one is queued or a fresh answer exists (prices are shared by every
 *             user of that provider: a second user never triggers a second search). New lookups are
 *             rate-limited per user. Only the provider name and the country are sent to the AI service.
 */
@Service
public class ResearchService {

    /** Same characters the AI service accepts for a provider name (price_lookup.validate_request). */
    private static final Pattern PROVIDER_NAME = Pattern.compile("^[\\p{L}\\p{N}_ .+&'’-]{1,60}$");

    private final ResearchRepository repository;
    private final Workflows workflows;
    private final Clock clock;
    private final String country;
    private final Duration freshness;
    private final Duration noFindingsFreshness;
    private final int maxRequestsPerHour;

    public ResearchService(ResearchRepository repository, Workflows workflows, Clock clock,
            @Value("${fortis.research.country:MA}") String country,
            @Value("${fortis.research.freshness:P7D}") Duration freshness,
            @Value("${fortis.research.no-findings-freshness:P1D}") Duration noFindingsFreshness,
            @Value("${fortis.research.max-requests-per-hour:10}") int maxRequestsPerHour) {
        this.noFindingsFreshness = noFindingsFreshness;
        this.repository = repository;
        this.workflows = workflows;
        this.clock = clock;
        this.country = country;
        this.freshness = freshness;
        this.maxRequestsPerHour = maxRequestsPerHour;
    }

    /**
     * How long an answer counts as current. An answer without a single verified price (nothing found, or
     * only prices whose page could not confirm them) expires sooner than verified prices: it can come from a
     * bad search day (engines rate-limiting, a page that did not load), and a week of "no price" would hide
     * real ones. The user sees nothing from such an answer anyway, since unverified prices are never shown.
     */
    private Duration keep(ResearchRepository.Lookup lookup) {
        return "NO_FINDINGS".equals(lookup.status()) || lookup.verifiedCount() == 0 ? noFindingsFreshness : freshness;
    }

    private boolean fresh(ResearchRepository.Lookup lookup, Instant now) {
        return lookup.completedAt() != null && lookup.completedAt().plus(keep(lookup)).isAfter(now);
    }

    /** "Disney+" -> "disney", "YouTube Premium" -> "youtubepremium" (the same key the AI service uses). */
    static String providerKey(String name) {
        String plain = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        String key = plain.replaceAll("[^a-z0-9]", "");
        return key.length() > 60 ? key.substring(0, 60) : key;
    }

    @Transactional(readOnly = true)
    public PriceCheckView view(UUID userId, UUID subscriptionId) {
        ResearchRepository.SubscriptionFacts sub = repository.subscription(userId, subscriptionId)
                .orElseThrow(SubscriptionNotFoundException::new);
        return view(sub);
    }

    @Transactional
    public PriceCheckView request(UUID userId, UUID subscriptionId) {
        ResearchRepository.SubscriptionFacts sub = repository.subscription(userId, subscriptionId)
                .orElseThrow(SubscriptionNotFoundException::new);
        String key = providerKey(sub.merchant());
        if (key.isEmpty() || !PROVIDER_NAME.matcher(sub.merchant().strip()).matches()) {
            return view(sub); // NOT_SUPPORTED: nothing to send
        }
        Instant now = clock.instant();
        Optional<ResearchRepository.Lookup> latest = repository.latest(key, country);
        boolean answeredRecently = latest.filter(l -> !l.queued() && !"FAILED".equals(l.status()) && fresh(l, now)).isPresent();
        if (latest.filter(ResearchRepository.Lookup::queued).isPresent() || answeredRecently) {
            return view(sub);
        }
        if (repository.requestsSince(userId, now.minus(Duration.ofHours(1))) >= maxRequestsPerHour) {
            throw new PriceCheckRateLimitedException();
        }
        repository.insertQueued(key, sub.merchant().strip(), country, userId, now).ifPresent(id ->
                workflows.start(Workflow.PRICE_CHECK, userId, id, "USER", new OutboxEvent.New("research-lookup:" + id, OutboxEvent.EventTypes.RESEARCH_LOOKUP_REQUESTED, id,
                        Map.of("lookupId", id.toString()))));
        return view(sub);
    }

    private PriceCheckView view(ResearchRepository.SubscriptionFacts sub) {
        String key = providerKey(sub.merchant());
        Instant now = clock.instant();
        if (key.isEmpty()) {
            return new PriceCheckView("NOT_SUPPORTED", sub.merchant(), country, null, null, List.of(), 0, null, null);
        }
        Optional<ResearchRepository.Lookup> latest = repository.latest(key, country);
        Optional<ResearchRepository.Lookup> answered = repository.latestAnswered(key, country).filter(l -> fresh(l, now));

        String status;
        if (latest.isEmpty()) {
            status = "NOT_CHECKED";
        } else if (latest.get().queued()) {
            status = "CHECKING";
        } else if ("FAILED".equals(latest.get().status())) {
            status = "FAILED";
        } else if (answered.isEmpty()) {
            status = "EXPIRED";
        } else {
            status = "NOT_SUPPORTED".equals(answered.get().status()) ? "NOT_SUPPORTED" : "DONE";
        }

        List<PriceCheckView.OfficialPrice> prices = answered.map(l -> repository.verifiedPrices(l.id(), now)).orElse(List.of());
        int matched = PriceComparison.matchPlan(sub.plan(), sub.currency(), sub.billingCycle(), prices, key);
        PriceCheckView.Comparison comparison = PriceComparison.compare(sub.plan(), sub.amount(), sub.currency(),
                sub.billingCycle(), prices, matched);
        List<PriceCheckView.OfficialPrice> marked = new ArrayList<>(prices.size());
        for (int i = 0; i < prices.size(); i++) {
            PriceCheckView.OfficialPrice p = prices.get(i);
            marked.add(new PriceCheckView.OfficialPrice(p.plan(), p.amount(), p.currency(), p.billingCycle(), p.taxTreatment(),
                    p.sourceUrl(), p.sourceDomain(), p.retrievedAt(), i == matched));
        }
        return new PriceCheckView(status, sub.merchant(), country,
                answered.map(ResearchRepository.Lookup::completedAt).orElse(null),
                answered.map(l -> l.completedAt().plus(keep(l))).orElse(null),
                marked, answered.map(l -> repository.unverifiedCount(l.id())).orElse(0), comparison,
                answered.map(ResearchRepository.Lookup::domainsVersion).orElse(null));
    }
}
