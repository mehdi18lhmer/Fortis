package com.fortis.recommendations;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.analysis.ValueAssessResponse;
import com.fortis.common.ai.AiServiceException;

/**
 * The backend side of the Recommendation Agent (ADR 0012, ARCHITECTURE.md §3.4, §10;
 * docs/contracts/ai-api-v1/README.md "Backend V1 integration").
 *
 * The LLM only WRITES the sentence. It never sets the value level, the recommendation status (DRAFT or
 * PRESENTED, still decided only by PolicyApprovals) or an action outside the template's set. So for each
 * subscription the result is one of two things:
 *   - the model's text, after Python's validators AND the checks below accepted it; or
 *   - "use today's template" (the call failed, the item was rejected, or a check below failed).
 *
 * Called by AnalysisService OUTSIDE the database transaction (it is a slow HTTP call). It never throws:
 * the analysis must never fail or retry because of the LLM.
 *
 * Off by default (fortis.recommendation.agent.enabled=false): then no call is made, no agent_runs row is
 * written, and every recommendation is exactly today's template.
 */
@Component
public class RecommendationAgent {

    private static final Logger log = LoggerFactory.getLogger(RecommendationAgent.class);

    /** Python takes at most 20 items (agents/recommendation.py MAX_ITEMS). More: templates for all (V1). */
    public static final int MAX_ITEMS = 20;
    /** Python refuses explanations over 400 characters; the backend checks again. */
    public static final int MAX_EXPLANATION_LENGTH = 400;
    /** The contract's limit on merchant and plan names (recommendation_wire.ItemIn). */
    static final int MAX_NAME_LENGTH = 200;

    /** agent_runs.model_id / prompt_version / agent_version are NOT NULL: say honestly that we got no answer. */
    static final String UNREPORTED = "unreported";

    /**
     * The backend's OWN copy of the allowed actions per policy level (same as RecommendationTemplates and
     * Python's recommendation_rules). An action outside this set is refused even if Python accepted it.
     */
    static final Map<String, Set<String>> ALLOWED_ACTIONS = Map.of(
            "HIGH", Set.of(RecommendationTemplates.KEEP),
            "MODERATE", Set.of(RecommendationTemplates.KEEP, RecommendationTemplates.REVIEW),
            "LOW", Set.of(RecommendationTemplates.REVIEW),
            "INSUFFICIENT_EVIDENCE", Set.of(RecommendationTemplates.KEEP));

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** The agent_runs status of each subscription that was SENT (CHECK agent_runs_status_valid). */
    public enum RunStatus {
        /** Python VALIDATED it and the backend's checks passed: the model's text is stored. */
        SUCCEEDED,
        /** Python's validators REJECTED it: the template is stored. */
        REJECTED_BY_VALIDATOR,
        /** Python VALIDATED it (or left it out), but a backend check failed: the template is stored. */
        FALLBACK_USED,
        /** No usable answer (error status, connection refused, bad answer): templates. */
        FAILED,
        /** The call ran out of time: templates. */
        TIMED_OUT
    }

    /**
     * Everything the agent may see about one subscription. Built by AnalysisService from the data it already
     * holds for this run; {@code assessment} is the one stored in the same transaction.
     */
    public record Subject(
            UUID subscriptionId,
            String merchant,
            String plan,
            String state,
            RecommendationGenerateRequest.Price price,
            ValueAssessResponse.Assessment assessment,
            RecommendationGenerateRequest.Questionnaire questionnaire,
            RecommendationGenerateRequest.Renewal renewal) {
    }

    /**
     * The result for one subscription that was sent.
     *
     * @param action      the model's action, only when status is SUCCEEDED
     * @param explanation the model's text, only when status is SUCCEEDED
     */
    public record ItemOutcome(RunStatus status, String action, String explanation) {

        public boolean usable() {
            return status == RunStatus.SUCCEEDED;
        }

        static ItemOutcome fallback(RunStatus status) {
            return new ItemOutcome(status, null, null);
        }
    }

    /**
     * What happened for one analysis run.
     *
     * @param requestId the request id sent to Python; null when nothing was sent
     * @param items     one outcome per subscription SENT (subscriptions not sent are absent: plain template,
     *                  no agent_runs row)
     * @param modelId   from the answer, or "unreported" when there was none
     * @param latencyMs Python's reported latency, or the backend's own measure when there was no answer
     */
    public record Proposals(String requestId, Map<UUID, ItemOutcome> items, String modelId, String promptVersion,
            String agentVersion, Integer latencyMs) {

        public static final Proposals NONE = new Proposals(null, Map.of(), UNREPORTED, UNREPORTED, UNREPORTED, null);

        /** null = this subscription was not sent to the agent. */
        public ItemOutcome forSubscription(UUID subscriptionId) {
            return items.get(subscriptionId);
        }

        /** One agent_runs row per item: unique (agent_role, request_id), and linked to one subscription. */
        public String runRequestId(UUID subscriptionId) {
            return requestId + ":" + subscriptionId;
        }
    }

    private final HttpRecommendationAgentClient client;
    private final boolean enabled;

    public RecommendationAgent(HttpRecommendationAgentClient client,
            @Value("${fortis.recommendation.agent.enabled:false}") boolean enabled) {
        this.client = client;
        this.enabled = enabled;
    }

    /** False by default (fortis.recommendation.agent.enabled): then nothing is built or sent. */
    public boolean enabled() {
        return enabled;
    }

    /**
     * Asks the agent once for all of the user's assessed subscriptions in this run.
     *
     * @param analysisRequestId the analysis run's request id (globally unique: "analysis:<event id>" or
     *                          "analysis:daily:<user>:<date>")
     * @param asOf              "today" in the user's time zone, as sent to /v1/analysis/run
     * @param subjects          every subscription assessed in this run, in the run's order
     * @return never null; {@link Proposals#NONE} when nothing was sent
     */
    public Proposals propose(String analysisRequestId, LocalDate asOf, List<Subject> subjects) {
        if (!enabled || subjects.isEmpty()) {
            return Proposals.NONE;
        }
        // Leave out what Python would refuse: one bad item would make the WHOLE request a 422.
        List<Subject> sendable = subjects.stream().filter(RecommendationAgent::sendable).toList();
        if (sendable.isEmpty() || sendable.size() > MAX_ITEMS) {
            return Proposals.NONE; // V1: more than 20 -> templates for all, no partial batches
        }
        // "All the user's subscriptions" only when nothing was left out; else the model gets no monthly total.
        boolean wholeSet = sendable.size() == subjects.size();
        RecommendationGenerateRequest request = new RecommendationGenerateRequest(
                RecommendationGenerateRequest.SCHEMA_VERSION, "recommendation:" + analysisRequestId, asOf, wholeSet,
                sendable.stream().map(RecommendationAgent::item).toList());

        long started = System.nanoTime();
        RecommendationGenerateResponse response;
        try {
            response = client.generate(request);
        } catch (RuntimeException e) {
            RunStatus status = timedOut(e) ? RunStatus.TIMED_OUT : RunStatus.FAILED;
            String code = e instanceof AiServiceException ai ? ai.code() : "UNEXPECTED_ERROR";
            log.warn("Recommendation Agent gave no usable answer ({}); templates kept for {} subscriptions",
                    code, sendable.size());
            return failedForAll(request.requestId(), sendable, status, elapsedMs(started));
        }
        return check(request.requestId(), sendable, response);
    }

    /** Per-item checks: anything that fails gets the template for that item only. */
    static Proposals check(String requestId, List<Subject> sent, RecommendationGenerateResponse response) {
        Map<String, List<RecommendationGenerateResponse.Item>> answered = new LinkedHashMap<>();
        for (RecommendationGenerateResponse.Item item : response.items()) {
            if (item != null && item.subscriptionId() != null) {
                answered.computeIfAbsent(item.subscriptionId(), k -> new ArrayList<>()).add(item);
            }
        }
        Map<UUID, ItemOutcome> outcomes = new LinkedHashMap<>();
        int succeeded = 0;
        for (Subject subject : sent) {
            List<RecommendationGenerateResponse.Item> matches =
                    answered.getOrDefault(subject.subscriptionId().toString(), List.of());
            ItemOutcome outcome = matches.size() == 1
                    ? outcome(subject, matches.getFirst(), sent)
                    : ItemOutcome.fallback(RunStatus.FALLBACK_USED); // missing or duplicated
            if (outcome.usable()) {
                succeeded++;
            }
            outcomes.put(subject.subscriptionId(), outcome);
        }
        // Answers about subscriptions we did not send are ignored: Python cannot make us touch anything else.
        log.info("Recommendation Agent: {} of {} suggestions validated, the others keep their template",
                succeeded, sent.size());
        RecommendationGenerateResponse.Agent agent = response.agent();
        return new Proposals(requestId, Collections.unmodifiableMap(outcomes), agent.modelId(),
                agent.promptVersion(), agent.agentVersion(),
                agent.latencyMs() == null ? null : Math.max(0, agent.latencyMs()));
    }

    private static ItemOutcome outcome(Subject subject, RecommendationGenerateResponse.Item item, List<Subject> sent) {
        if (RecommendationGenerateResponse.REJECTED.equals(item.status())) {
            return ItemOutcome.fallback(RunStatus.REJECTED_BY_VALIDATOR);
        }
        if (!RecommendationGenerateResponse.VALIDATED.equals(item.status())) {
            return ItemOutcome.fallback(RunStatus.FALLBACK_USED);
        }
        Set<String> allowed = ALLOWED_ACTIONS.getOrDefault(subject.assessment().level(), Set.of());
        if (item.action() == null || !allowed.contains(item.action())) {
            return ItemOutcome.fallback(RunStatus.FALLBACK_USED); // never trust an action outside the template's
        }
        String text = item.explanation() == null ? "" : item.explanation().strip();
        if (!acceptableText(text, sent)) {
            return ItemOutcome.fallback(RunStatus.FALLBACK_USED);
        }
        return new ItemOutcome(RunStatus.SUCCEEDED, item.action(), text);
    }

    /**
     * The last backend checks on the text (Python's validators did the real work): not empty, not too long,
     * no control characters, and no id of any kind (the app must never show an internal id).
     */
    static boolean acceptableText(String text, List<Subject> sent) {
        if (text.isEmpty() || text.length() > MAX_EXPLANATION_LENGTH) {
            return false;
        }
        if (text.chars().anyMatch(c -> Character.isISOControl(c))) {
            return false;
        }
        if (UUID_TEXT.matcher(text).find()) {
            return false;
        }
        return sent.stream().noneMatch(s -> text.contains(s.subscriptionId().toString()));
    }

    /** True when Python would accept this item (recommendation_wire.ItemIn + the Financial Analyzer). */
    static boolean sendable(Subject s) {
        ValueAssessResponse.Assessment a = s.assessment();
        return a != null
                && ALLOWED_ACTIONS.containsKey(a.level())
                && a.financial() != null // null = the policy found the price unusable; Python would answer 422
                && s.state() != null
                && s.merchant() != null && !s.merchant().isBlank() && s.merchant().length() <= MAX_NAME_LENGTH
                && (s.plan() == null || s.plan().length() <= MAX_NAME_LENGTH)
                && s.price() != null;
    }

    private static RecommendationGenerateRequest.Item item(Subject s) {
        ValueAssessResponse.Assessment a = s.assessment();
        return new RecommendationGenerateRequest.Item(
                s.subscriptionId().toString(),
                s.merchant().strip(),
                s.plan() == null || s.plan().isBlank() ? null : s.plan().strip(),
                s.state(),
                s.price(),
                new RecommendationGenerateRequest.Assessment(a.level(), a.evidenceQuality(), a.provisional(),
                        a.usageMissing(), a.policyVersion(), a.reasons() == null ? List.of() : a.reasons()),
                s.questionnaire(),
                s.renewal(),
                null, // price_check: null until the rounding rule is agreed (ADR 0014 §6)
                null); // usage: null until a usage-coverage policy is approved (ADR 0011)
    }

    private static Proposals failedForAll(String requestId, List<Subject> sent, RunStatus status, int latencyMs) {
        Map<UUID, ItemOutcome> outcomes = new LinkedHashMap<>();
        sent.forEach(s -> outcomes.put(s.subscriptionId(), ItemOutcome.fallback(status)));
        return new Proposals(requestId, Collections.unmodifiableMap(outcomes), UNREPORTED, UNREPORTED, UNREPORTED,
                latencyMs);
    }

    /** A read timeout surfaces as AI_UNREACHABLE; its cause chain tells a timeout from a refused connection. */
    static boolean timedOut(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SocketTimeoutException || t instanceof HttpTimeoutException) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }

    private static int elapsedMs(long startedNanos) {
        long ms = (System.nanoTime() - startedNanos) / 1_000_000;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0, ms));
    }
}
