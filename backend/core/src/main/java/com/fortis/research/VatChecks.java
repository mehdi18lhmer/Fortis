package com.fortis.research;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;

/**
 * The billing country's VAT rate, read by the Research Agent on the country's tax authority site (ARCHITECTURE.md
 * §3.2 priority 3 "official tax source", §19.11; ADR 0017).
 *
 * <p>A VAT check is a research lookup of the reserved provider key {@link #KEY} (no merchant can have it, see
 * {@link ResearchService#providerKey}), run as the RESEARCH_LOOKUP job of a PRICE_CHECK workflow: the same tables,
 * worker and orchestration as a price check, no new migration. Only the country code leaves Fortis.
 *
 * <p>It is started when a user asks for a price check and by the daily price watch, and only when due:
 * <ul>
 *   <li>a verified answer (or "country not supported") stays current for {@code fortis.research.tax-freshness}
 *       (30 days: VAT rates change rarely and by law);</li>
 *   <li>an answer without a verified rate is retried after {@code no-findings-freshness} (a day) when an earlier
 *       check had verified one (a bad search day), otherwise after {@code watch-interval} (a week), so a country
 *       whose rate is only in PDFs does not use the free model tier every day.</li>
 * </ul>
 *
 * <p>What is shown ({@link #current}) is deterministic: only VERIFIED rates from the tax authority's own pages, not
 * expired. One rate for electronic / digital services wins; else the one standard rate; two different rates of the
 * same kind are not certain, so nothing is shown.
 */
@Component
public class VatChecks {

    /** The reserved provider key of a VAT lookup in research_lookups / research_findings. */
    public static final String KEY = "vat";
    static final String NAME = "VAT";

    private final ResearchRepository repository;
    private final Workflows workflows;
    private final Clock clock;
    private final String country;
    private final Duration freshness;
    private final Duration retryAfterEmpty;
    private final Duration emptyWait;

    public VatChecks(ResearchRepository repository, Workflows workflows, Clock clock,
            @Value("${fortis.research.country:MA}") String country,
            @Value("${fortis.research.tax-freshness:P30D}") Duration freshness,
            @Value("${fortis.research.no-findings-freshness:P1D}") Duration retryAfterEmpty,
            @Value("${fortis.research.watch-interval:P7D}") Duration emptyWait) {
        this.repository = repository;
        this.workflows = workflows;
        this.clock = clock;
        this.country = country;
        this.freshness = freshness;
        this.retryAfterEmpty = retryAfterEmpty;
        this.emptyWait = emptyWait;
    }

    /** How long the findings of a VAT check stay current. */
    public Duration freshness() {
        return freshness;
    }

    private Duration waitAfter(ResearchRepository.Lookup answer) {
        if (answer.verifiedCount() > 0 || "NOT_SUPPORTED".equals(answer.status())) {
            return freshness;
        }
        return repository.previousVerified(KEY, country, answer.id(), 1).isEmpty() ? emptyWait : retryAfterEmpty;
    }

    /**
     * Queues a VAT check of the billing country unless one is queued or a current answer exists. Must run inside the
     * caller's transaction (the lookup row and its job are created together).
     *
     * @param runUserId the user the PRICE_CHECK workflow run is recorded under (the asking user, or for the watch a
     *                  subscriber): runs are per user. The lookup itself has no requested_by, so it never uses up
     *                  that user's price-check limit.
     * @return the new lookup's id, if one was queued
     */
    public Optional<UUID> startIfDue(UUID runUserId, String trigger) {
        Instant now = clock.instant();
        if (repository.latest(KEY, country).filter(ResearchRepository.Lookup::queued).isPresent()) {
            return Optional.empty();
        }
        Optional<ResearchRepository.Lookup> answered = repository.latestAnswered(KEY, country);
        if (answered.filter(l -> l.completedAt().plus(waitAfter(l)).isAfter(now)).isPresent()) {
            return Optional.empty();
        }
        Optional<UUID> id = repository.insertQueued(KEY, NAME, country, null, now);
        id.ifPresent(lookupId -> workflows.start(Workflow.PRICE_CHECK, runUserId, lookupId, trigger,
                new OutboxEvent.New("research-lookup:" + lookupId, OutboxEvent.EventTypes.RESEARCH_LOOKUP_REQUESTED,
                        lookupId, Map.of("lookupId", lookupId.toString(), "reason", "VAT"))));
        return id;
    }

    /** The verified VAT rate of the billing country now, or null (see the class comment). */
    public PriceCheckView.CountryVat current() {
        Instant now = clock.instant();
        return repository.latestAnswered(KEY, country)
                .map(l -> choose(country, repository.verifiedTaxRates(l.id(), now), l.domainsVersion()))
                .orElse(null);
    }

    /** One DIGITAL_SERVICES rate, else one STANDARD rate; null when none or not certain. */
    static PriceCheckView.CountryVat choose(String country, List<ResearchRepository.TaxRate> rates, String domainsVersion) {
        for (String kind : List.of("DIGITAL_SERVICES", "STANDARD")) {
            List<ResearchRepository.TaxRate> ofKind = rates.stream().filter(r -> kind.equals(r.rateKind())).toList();
            if (ofKind.isEmpty()) {
                continue;
            }
            long distinct = ofKind.stream().map(r -> new BigDecimal(r.ratePercent()).stripTrailingZeros()).distinct().count();
            if (distinct != 1) {
                return null; // two different rates of the same kind: Fortis cannot tell which one applies
            }
            ResearchRepository.TaxRate r = ofKind.get(0);
            return new PriceCheckView.CountryVat(country, new BigDecimal(r.ratePercent()).stripTrailingZeros().toPlainString(),
                    kind, r.appliesTo(), r.sourceUrl(), r.sourceDomain(), r.retrievedAt(), domainsVersion);
        }
        return null;
    }
}
