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
import com.fortis.questionnaire.QuestionnaireRepository;
import com.fortis.recommendations.RecommendationAgent;
import com.fortis.recommendations.RecommendationGenerateRequest;
import com.fortis.recommendations.RecommendationService;
import com.fortis.reminders.ReminderRepository;
import com.fortis.reminders.ReminderService;
import com.fortis.reminders.ReminderPreferenceRepository;
import com.fortis.notifications.NotificationRepository;
import com.fortis.subscriptions.Overlaps;
import com.fortis.subscriptions.SubscriptionQueryRepository;
import com.fortis.subscriptions.SubscriptionRepository;
import com.fortis.subscriptions.SubscriptionRepository.ForAnalysis;
import com.fortis.users.UserRepository;

/**
 * STEP A — One analysis for one user (ARCHITECTURE.md §8.1, §8.3, §18 steps 6-7):
 *
 *   read (user's subscriptions + reminder history)
 *     -> build request -> Python POST /v1/analysis/run          (NO transaction: it is a slow call)
 *     -> STEP B: prices + latest answers -> Python POST /v1/value/assess   (no transaction either)
 *     -> Recommendation Agent: POST /v1/recommendations/generate (no transaction; off by default;
 *        never fails the run: any problem = the template for that subscription, ADR 0012)
 *     -> ONE transaction: analysis_runs + analysis_results
 *                         + each due reminder AND its outbox event
 *                         + cancel the queued reminders that are no longer right
 *                         + STEP B: one value_assessments row + one recommendation per subscription
 *                           (the agent's validated text, else the template) + its agent_runs row
 *                         + STEP C: an in-app notice for each new group of subscriptions that may do the
 *                           same job (Overlaps; a fixed category list, no model)
 *
 * Same shape as DiscoveryService: the HTTP call is outside the transaction, the writes are inside.
 */
@Service
public class AnalysisService {

    private final SubscriptionRepository subscriptions;
    private final ReminderRepository reminders;
    private final ReminderService reminderService;
    private final ReminderPreferenceRepository reminderPreferences;
    private final AnalysisRunRepository runs;
    private final AnalysisRequestBuilder builder;
    private final AnalysisClient client;
    private final UserRepository users;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final ValueClient valueClient;
    private final QuestionnaireRepository questionnaires;
    private final ValueAssessmentRepository assessments;
    private final RecommendationService recommendations;
    private final RecommendationAgent recommendationAgent;
    private final SubscriptionQueryRepository subscriptionViews;
    private final NotificationRepository notifications;

    public AnalysisService(SubscriptionRepository subscriptions, ReminderRepository reminders,
            ReminderService reminderService, ReminderPreferenceRepository reminderPreferences,
            AnalysisRunRepository runs, AnalysisRequestBuilder builder,
            AnalysisClient client, UserRepository users, TransactionTemplate transaction, Clock clock,
            ValueClient valueClient, QuestionnaireRepository questionnaires, ValueAssessmentRepository assessments,
            RecommendationService recommendations, RecommendationAgent recommendationAgent,
            SubscriptionQueryRepository subscriptionViews, NotificationRepository notifications) {
        this.subscriptions = subscriptions;
        this.reminders = reminders;
        this.reminderService = reminderService;
        this.reminderPreferences = reminderPreferences;
        this.runs = runs;
        this.builder = builder;
        this.client = client;
        this.users = users;
        this.transaction = transaction;
        this.clock = clock;
        this.valueClient = valueClient;
        this.questionnaires = questionnaires;
        this.assessments = assessments;
        this.recommendations = recommendations;
        this.recommendationAgent = recommendationAgent;
        this.subscriptionViews = subscriptionViews;
        this.notifications = notifications;
    }

    /** What happened (for logs and tests). */
    public record Outcome(String status, int remindersQueued, int remindersCancelled, int assessments) {
        static final Outcome ALREADY_DONE = new Outcome("ALREADY_DONE", 0, 0, 0);
        static final Outcome NOTHING_TO_ANALYZE = new Outcome("NOTHING_TO_ANALYZE", 0, 0, 0);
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
        Integer leadDays = reminderPreferences.configured(userId).orElse(null);
        AnalysisRunRequest request = builder.build(userId, requestId, asOf, zone, subs, reminders.history(userId), leadDays);

        AnalysisRunResponse response = client.run(request); // slow: outside any transaction

        // STEP B: the value policy, with each subscription's raw price and its latest answers.
        Map<UUID, QuestionnaireRepository.Stored> answers = new LinkedHashMap<>();
        for (ForAnalysis s : subs) {
            questionnaires.latest(userId, s.id()).ifPresent(q -> answers.put(s.id(), q));
        }
        ValueAssessResponse value = valueClient.assess(valueRequest(requestId, subs, answers));

        // The Recommendation Agent writes the sentences (or not: then templates). Slow, so also outside the
        // transaction. It never throws, so the LLM can never fail or retry this analysis.
        RecommendationAgent.Proposals proposals = !recommendationAgent.enabled() ? RecommendationAgent.Proposals.NONE
                : recommendationAgent.propose(requestId, asOf, agentSubjects(userId, subs, answers, value));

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
            int assessed = storeValue(userId, runId, value, subs, answers, proposals, now);
            // STEP C: subscriptions that may do the same job → one in-app notice per new group (deterministic,
            // ServiceCategories list; never advice to cancel).
            for (Overlaps.Overlap overlap : Overlaps.find(subscriptionViews.findAll(userId, asOf))) {
                notifications.recordOverlap(userId, overlap, now);
            }
            return new Outcome(response.status(), queued, cancelled, assessed);
        });
    }

    /** STEP B: the value request — raw prices (same as for the Financial Analyzer) + answers, never notes. */
    private static ValueAssessRequest valueRequest(String requestId, List<ForAnalysis> subs,
            Map<UUID, QuestionnaireRepository.Stored> answers) {
        List<ValueAssessRequest.Item> items = new ArrayList<>();
        for (ForAnalysis s : subs) {
            AnalysisRunRequest.Price p = AnalysisRequestBuilder.price(s);
            QuestionnaireRepository.Stored q = answers.get(s.id());
            items.add(new ValueAssessRequest.Item(
                    s.id().toString(),
                    new ValueAssessRequest.Price(p.amount(), p.currency(), p.billingCycle()),
                    q == null ? null : new ValueAssessRequest.Questionnaire(
                            q.id().toString(), q.questionnaireVersion(), q.answers().importance(),
                            q.answers().satisfaction(), q.answers().affordability(), q.answers().replaceability(),
                            q.answers().purpose())));
        }
        return new ValueAssessRequest(AnalysisRunRequest.SCHEMA_VERSION, "value:" + requestId, items);
    }

    /**
     * What the Recommendation Agent may see: per assessed subscription, the same raw price and answers as
     * /v1/value/assess, the assessment Python just returned (stored below, unchanged), the names, and a
     * renewal date only when the Monitoring Engine would accept its basis. Never notes or evidence.
     */
    private List<RecommendationAgent.Subject> agentSubjects(UUID userId, List<ForAnalysis> subs,
            Map<UUID, QuestionnaireRepository.Stored> answers, ValueAssessResponse value) {
        Map<String, ValueAssessResponse.Assessment> byId = new LinkedHashMap<>();
        value.assessments().forEach(a -> byId.putIfAbsent(a.subscriptionId(), a));
        Map<UUID, SubscriptionRepository.Names> names = subscriptions.namesForUser(userId);
        List<RecommendationAgent.Subject> subjects = new ArrayList<>();
        for (ForAnalysis s : subs) {
            ValueAssessResponse.Assessment a = byId.get(s.id().toString());
            if (a == null) {
                continue; // not assessed in this run: no recommendation is stored for it either
            }
            SubscriptionRepository.Names n = names.get(s.id());
            AnalysisRunRequest.Price p = AnalysisRequestBuilder.price(s);
            AnalysisRunRequest.Schedule schedule = AnalysisRequestBuilder.schedule(s);
            QuestionnaireRepository.Stored q = answers.get(s.id());
            subjects.add(new RecommendationAgent.Subject(
                    s.id(),
                    n == null ? null : n.merchant(),
                    n == null ? null : n.plan(),
                    s.state(),
                    new RecommendationGenerateRequest.Price(p.amount(), p.currency(), p.billingCycle()),
                    a,
                    q == null ? null : new RecommendationGenerateRequest.Questionnaire(
                            q.id().toString(), q.questionnaireVersion(), q.answers().importance(),
                            q.answers().satisfaction(), q.answers().affordability(), q.answers().replaceability(),
                            q.answers().purpose()),
                    schedule.nextRenewalOn() == null ? null
                            : new RecommendationGenerateRequest.Renewal(schedule.nextRenewalOn(), schedule.renewalDateBasis())));
        }
        return subjects;
    }

    /** STEP B: one assessment + one recommendation (agent text or template) per subscription we sent. */
    private int storeValue(UUID userId, UUID runId, ValueAssessResponse value, List<ForAnalysis> subs,
            Map<UUID, QuestionnaireRepository.Stored> answers, RecommendationAgent.Proposals proposals, Instant now) {
        Map<String, ForAnalysis> byId = new LinkedHashMap<>();
        subs.forEach(s -> byId.put(s.id().toString(), s));
        int stored = 0;
        Set<String> done = new java.util.HashSet<>();
        for (ValueAssessResponse.Assessment a : value.assessments()) {
            ForAnalysis s = byId.get(a.subscriptionId());
            if (s == null || !done.add(a.subscriptionId())) {
                continue; // not a subscription we sent, or a second answer for it: ignore
            }
            QuestionnaireRepository.Stored q = answers.get(s.id());
            UUID assessmentId = assessments.insert(userId, s.id(), runId, q == null ? null : q.id(), a, now);
            recommendations.recordForAssessment(userId, s.id(), assessmentId, runId, a, s.evidenceIds(), proposals, now);
            stored++;
        }
        return stored;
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
