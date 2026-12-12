package com.fortis.research;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.JdbcOutbox.FailureResult;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.orchestration.JobReports;

/**
 * Runs queued price lookups (RESEARCH_LOOKUP_REQUESTED): calls the AI service outside any transaction,
 * then stores the findings, the lookup result and an agent_runs audit row together. The AI service
 * unreachable / busy -> retry with backoff; a refused request (422) or MAX_ATTEMPTS -> FAILED.
 * When the lookup found verified prices, PriceChangeNotifier compares them with earlier checks in the same
 * transaction and tells the users whose plan changed. A lookup of the reserved key {@link VatChecks#KEY} is the
 * country's VAT check: it calls the tax lookup instead and stores VAT rates (ADR 0017).
 */
@Component
public class ResearchWorker {

    private static final Logger log = LoggerFactory.getLogger(ResearchWorker.class);

    static final int BATCH = 2;
    static final int MAX_ATTEMPTS = 3;
    static final Duration LEASE = Duration.ofMinutes(5);
    static final Duration FIRST_BACKOFF = Duration.ofMinutes(1);
    /** Bounds on the wait after the model provider's daily limit (HTTP 429 + Retry-After from the AI service). */
    static final Duration MIN_QUOTA_WAIT = Duration.ofMinutes(5);
    static final Duration MAX_QUOTA_WAIT = Duration.ofHours(6);
    static final Duration DEFAULT_QUOTA_WAIT = Duration.ofMinutes(30);

    private final JdbcOutbox outbox;
    private final JobReports reports;
    private final ResearchClient client;
    private final ResearchRepository repository;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration freshness;
    private final PriceChangeNotifier priceChanges;
    private final VatChecks vat;

    public ResearchWorker(JdbcOutbox outbox, ResearchClient client, ResearchRepository repository,
            TransactionTemplate transaction, Clock clock, @Value("${fortis.research.freshness:P7D}") Duration freshness, JobReports reports,
            PriceChangeNotifier priceChanges, VatChecks vat) {
        this.vat = vat;
        this.priceChanges = priceChanges;
        this.outbox = outbox;
        this.reports = reports;
        this.client = client;
        this.repository = repository;
        this.transaction = transaction;
        this.clock = clock;
        this.freshness = freshness;
    }

    @Scheduled(fixedDelayString = "${fortis.workers.poll-interval:PT5S}")
    public void poll() {
        processDue();
    }

    public int processDue() {
        var events = outbox.claimDue(OutboxEvent.EventTypes.RESEARCH_LOOKUP_REQUESTED, BATCH, LEASE);
        for (OutboxEvent event : events) {
            handle(event);
        }
        return events.size();
    }

    private void handle(OutboxEvent event) {
        reports.started(event);
        UUID lookupId;
        try {
            lookupId = UUID.fromString(String.valueOf(event.payload().get("lookupId")));
        } catch (IllegalArgumentException e) {
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.failed(event, "BAD_PAYLOAD");
            return;
        }
        var lookup = repository.find(lookupId).filter(ResearchRepository.Lookup::queued);
        if (lookup.isEmpty()) {
            if (!outbox.markProcessed(event)) {
                return;
            }
            reports.succeeded(event, "ALREADY_DONE");
            return;
        }
        boolean vatCheck = VatChecks.KEY.equals(lookup.get().provider());
        LookupResponse response = null;
        TaxLookupResponse taxes = null;
        try {
            if (vatCheck) {
                taxes = client.taxLookup(new TaxLookupRequest(LookupRequest.SCHEMA_VERSION, lookupId.toString(),
                        lookup.get().country()));
            } else {
                response = client.lookup(new LookupRequest(LookupRequest.SCHEMA_VERSION, lookupId.toString(),
                        lookup.get().providerName(), null, lookup.get().country()));
            }
        } catch (AiServiceException e) {
            boolean refused = "AI_HTTP_422".equals(e.code());
            Duration quota = quotaWait(e);
            FailureResult failure;
            if (refused) {
                Boolean committed = transaction.execute(tx -> {
                    if (!outbox.markProcessed(event)) {
                        return false;
                    }
                    repository.finish(lookupId, "FAILED", 0, 0, null, e.code(), clock.instant());
                    return true;
                });
                if (!Boolean.TRUE.equals(committed)) {
                    return;
                }
                failure = FailureResult.GAVE_UP;
            } else {
                failure = retryLater(outbox, event, e.code(), MAX_ATTEMPTS, FIRST_BACKOFF, quota, clock);
                if (failure == FailureResult.CLAIM_LOST) {
                    return;
                }
            }
            boolean gaveUp = failure == FailureResult.GAVE_UP;
            if (gaveUp && !refused) {
                transaction.executeWithoutResult(tx -> {
                    repository.finish(lookupId, "FAILED", 0, 0, null, e.code(), clock.instant());
                });
            }
            reports.attemptFailed(event, e.code(), gaveUp);
            if (!quota.isZero() && !gaveUp) {
                log.warn("research lookup={} waits {} for the model's daily limit (not counted as an attempt)", lookupId, quota);
            } else {
                log.warn("research lookup={} attempt {} failed with {}{}", lookupId, event.retryCount() + 1, e.code(),
                        gaveUp ? " (gave up)" : "");
            }
            return;
        }
        if (vatCheck) {
            storeTaxes(event, lookupId, lookup.get(), taxes);
        } else {
            store(event, lookupId, lookup.get(), response);
        }
    }

    /**
     * How long to wait before the next attempt when the AI service answered 429: Groq's daily limit is used up, and
     * every early retry spends tokens on its first calls and pushes the refill further. Its Retry-After, kept within
     * 5 minutes and 6 hours (30 minutes without one). Zero for any other failure (the normal backoff applies).
     */
    static Duration quotaWait(AiServiceException e) {
        if (!"AI_HTTP_429".equals(e.code())) {
            return Duration.ZERO;
        }
        Duration wait = e.retryAfter() == null ? DEFAULT_QUOTA_WAIT : e.retryAfter();
        return wait.compareTo(MIN_QUOTA_WAIT) < 0 ? MIN_QUOTA_WAIT : wait.compareTo(MAX_QUOTA_WAIT) > 0 ? MAX_QUOTA_WAIT : wait;
    }

    /** How long a check may keep waiting for the model's daily budget before it is given up. */
    static final Duration QUOTA_GIVE_UP_AFTER = Duration.ofHours(24);

    /**
     * Schedules the next attempt after a failed AI call. A quota wait ({@code quota} > 0, see {@link #quotaWait}) is
     * postponed without counting an attempt, for up to {@link #QUOTA_GIVE_UP_AFTER}; any other failure uses the normal
     * backoff and attempt limit.
     *
     * @return the scheduled outcome, or {@link FailureResult#CLAIM_LOST} if the lease is no longer owned
     */
    static FailureResult retryLater(JdbcOutbox outbox, OutboxEvent event, String code, int maxAttempts, Duration firstBackoff,
            Duration quota, Clock clock) {
        return quota.isZero()
                ? outbox.failWithBackoff(event, code, maxAttempts, firstBackoff)
                : outbox.postpone(event, code, clock.instant().plus(quota), QUOTA_GIVE_UP_AFTER);
    }

    /** A VAT check (ADR 0017): rates only, no price comparison and no price-change notice. */
    private void storeTaxes(OutboxEvent event, UUID lookupId, ResearchRepository.Lookup lookup, TaxLookupResponse response) {
        Instant now = clock.instant();
        String status = switch (response.status()) {
            case TaxLookupResponse.COUNTRY_NOT_SUPPORTED -> "NOT_SUPPORTED";
            case LookupResponse.COMPLETED -> response.findings().isEmpty() ? "NO_FINDINGS" : "COMPLETED";
            default -> "NO_FINDINGS";
        };
        int verified = (int) response.findings().stream().filter(TaxLookupResponse.Rate::verified).count();
        Boolean committed = transaction.execute(tx -> {
            if (!outbox.markProcessed(event)) {
                return false;
            }
            for (TaxLookupResponse.Rate r : response.findings()) {
                repository.insertTaxFinding(lookupId, lookup.country(), r, response.domainsVersion(), now,
                        now.plus(vat.freshness()));
            }
            repository.finish(lookupId, status, response.findings().size(), verified, response.domainsVersion(), null, now);
            if (response.agent() != null) {
                repository.insertAgentRun(lookupId, response.agent(), response.searches(), "SUCCEEDED");
            }
            return true;
        });
        if (!Boolean.TRUE.equals(committed)) {
            return;
        }
        reports.succeeded(event, status);
        log.info("research lookup={} VAT country={} status={} rates={} verified={}", lookupId, lookup.country(), status,
                response.findings().size(), verified);
    }

    private void store(OutboxEvent event, UUID lookupId, ResearchRepository.Lookup lookup, LookupResponse response) {
        Instant now = clock.instant();
        String status = switch (response.status()) {
            case LookupResponse.PROVIDER_NOT_SUPPORTED -> "NOT_SUPPORTED";
            case LookupResponse.COMPLETED -> response.findings().isEmpty() ? "NO_FINDINGS" : "COMPLETED";
            default -> "NO_FINDINGS";
        };
        int verified = (int) response.findings().stream().filter(LookupResponse.Finding::verified).count();
        Boolean committed = transaction.execute(tx -> {
            if (!outbox.markProcessed(event)) {
                return false;
            }
            for (LookupResponse.Finding f : response.findings()) {
                repository.insertFinding(lookupId, lookup.provider(), lookup.country(), f, response.domainsVersion(), now,
                        now.plus(freshness));
            }
            repository.finish(lookupId, status, response.findings().size(), verified, response.domainsVersion(), null, now);
            if (verified > 0) {
                // Same transaction: the new prices and any price-change notice are saved together or not at all.
                priceChanges.afterLookup(lookup, now);
            }
            if (response.agent() != null) {
                repository.insertAgentRun(lookupId, response.agent(), response.searches(), "SUCCEEDED");
            }
            return true;
        });
        if (!Boolean.TRUE.equals(committed)) {
            return;
        }
        reports.succeeded(event, status);
        log.info("research lookup={} provider={} status={} findings={} verified={}", lookupId, lookup.provider(), status,
                response.findings().size(), verified);
    }
}
