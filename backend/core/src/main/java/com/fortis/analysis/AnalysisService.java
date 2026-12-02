package com.fortis.analysis;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fortis.common.ai.AiServiceException;
import com.fortis.reminders.ReminderRepository;
import com.fortis.reminders.ReminderService;
import com.fortis.subscriptions.SubscriptionRepository;
import com.fortis.subscriptions.SubscriptionRepository.ForAnalysis;
import com.fortis.users.UserRepository;

/**
 * STEP A — One analysis for one user (ARCHITECTURE.md §8.1, §8.3, §18 steps 6-7):
 *
 *   read (user's subscriptions + reminder history)
 *     -> build request -> Python POST /v1/analysis/run          (NO transaction: it is a slow call)
 *     -> ONE transaction: analysis_runs + analysis_results
 *                         + each due reminder AND its outbox event
 *                         + cancel the queued reminders that are no longer right
 *
 * Same shape as DiscoveryService: the HTTP call is outside the transaction, the writes are inside.
 */
@Service
public class AnalysisService {

    private final SubscriptionRepository subscriptions;
    private final ReminderRepository reminders;
    private final ReminderService reminderService;
    private final AnalysisRunRepository runs;
    private final AnalysisRequestBuilder builder;
    private final AnalysisClient client;
    private final UserRepository users;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public AnalysisService(SubscriptionRepository subscriptions, ReminderRepository reminders,
            ReminderService reminderService, AnalysisRunRepository runs, AnalysisRequestBuilder builder,
            AnalysisClient client, UserRepository users, TransactionTemplate transaction, Clock clock) {
        this.subscriptions = subscriptions;
        this.reminders = reminders;
        this.reminderService = reminderService;
        this.runs = runs;
        this.builder = builder;
        this.client = client;
        this.users = users;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** What happened (for logs and tests). */
    public record Outcome(String status, int remindersQueued, int remindersCancelled) {
        static final Outcome ALREADY_DONE = new Outcome("ALREADY_DONE", 0, 0);
        static final Outcome NOTHING_TO_ANALYZE = new Outcome("NOTHING_TO_ANALYZE", 0, 0);
    }

    /** Runs with "today" in the user's own time zone. */
    public Outcome run(UUID userId, String requestId) {
        ZoneId zone = users.timeZone(userId);
        return run(userId, requestId, LocalDate.now(clock.withZone(zone)), zone);
    }

    /**
     * Runs as if today were {@code asOf} (tests use this to move through time).
     *
     * @throws AiServiceException when Python could not answer: nothing is written, retry later
     */
    public Outcome run(UUID userId, String requestId, LocalDate asOf, ZoneId zone) {
        if (runs.exists(userId, requestId)) {
            return Outcome.ALREADY_DONE; // the outbox delivered the same event twice
        }
        List<ForAnalysis> subs = subscriptions.findForAnalysis(userId);
        if (subs.isEmpty()) {
            return Outcome.NOTHING_TO_ANALYZE;
        }
        AnalysisRunRequest request = builder.build(userId, requestId, asOf, zone, subs, reminders.history(userId));

        AnalysisRunResponse response = client.run(request); // slow: outside any transaction

        // Only act on subscriptions WE sent. Python cannot make us touch anything else.
        Set<String> sent = subs.stream().map(s -> s.id().toString()).collect(Collectors.toSet());
        Instant now = clock.instant();

        return transaction.execute(tx -> {
            UUID runId = runs.insertRun(userId, requestId, now, zone.getId(), response.status(),
                    versions(response), now).orElse(null);
            if (runId == null) {
                return Outcome.ALREADY_DONE; // another worker stored it a moment ago
            }
            storeFinancial(userId, runId, response.financial(), sent);
            storeMonitoring(userId, runId, response.monitoring(), sent);

            int queued = 0;
            for (AnalysisRunResponse.Candidate candidate : response.monitoring().candidates()) {
                if (sent.contains(candidate.subscriptionId()) && reminderService.queueDue(userId, candidate, zone)) {
                    queued++;
                }
            }
            int cancelled = 0;
            for (AnalysisRunResponse.Superseded superseded : response.monitoring().superseded()) {
                if (sent.contains(superseded.subscriptionId()) && reminderService.cancelSuperseded(userId, superseded)) {
                    cancelled++;
                }
            }
            return new Outcome(response.status(), queued, cancelled);
        });
    }

    private static Map<String, String> versions(AnalysisRunResponse r) {
        Map<String, String> v = new LinkedHashMap<>();
        v.put("orchestrator", r.orchestratorVersion());
        v.put("financial", r.financial().componentVersion());
        v.put("monitoring", r.monitoring().componentVersion());
        v.values().removeIf(java.util.Objects::isNull);
        return v;
    }

    /** One FINANCIAL row per subscription: the equivalents, original amount and the assumption used. */
    private void storeFinancial(UUID userId, UUID runId, AnalysisRunResponse.Financial financial, Set<String> sent) {
        for (AnalysisRunResponse.FinancialItem item : financial.items()) {
            if (!sent.contains(item.subscriptionId())) {
                continue;
            }
            String completeness = switch (item.status()) {
                case "COMPUTED" -> "COMPLETE";
                case "INVALID" -> "INSUFFICIENT";
                default -> "PARTIAL"; // UNKNOWN_AMOUNT / UNKNOWN_BILLING_CYCLE: honest, not zero
            };
            runs.insertResult(userId, runId, UUID.fromString(item.subscriptionId()), "FINANCIAL", item, completeness);
        }
    }

    /** One MONITORING row per subscription: the engine's statuses (why a reminder was or was not planned). */
    private void storeMonitoring(UUID userId, UUID runId, AnalysisRunResponse.Monitoring monitoring, Set<String> sent) {
        Map<String, List<AnalysisRunResponse.Status>> bySubscription = new LinkedHashMap<>();
        for (AnalysisRunResponse.Status status : monitoring.statuses()) {
            if (sent.contains(status.subscriptionId())) {
                bySubscription.computeIfAbsent(status.subscriptionId(), k -> new ArrayList<>()).add(status);
            }
        }
        bySubscription.forEach((subscriptionId, statuses) -> {
            boolean noDate = statuses.stream().allMatch(s -> s.targetDate() == null);
            runs.insertResult(userId, runId, UUID.fromString(subscriptionId), "MONITORING",
                    Map.of("statuses", statuses), noDate ? "INSUFFICIENT" : "COMPLETE");
        });
    }
}
