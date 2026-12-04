package com.fortis.chat;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fortis.analysis.PolicyApprovals;
import com.fortis.analysis.ValueAssessmentRepository;
import com.fortis.analysis.ValueAssessmentView;
import com.fortis.recommendations.RecommendationQueryRepository;
import com.fortis.recommendations.RecommendationView;
import com.fortis.subscriptions.SubscriptionQueryRepository;
import com.fortis.subscriptions.SubscriptionView;
import com.fortis.users.UserRepository;

/**
 * The approved read-only tools of the Chatbot Agent (ARCHITECTURE.md §3.5), run by Spring Boot.
 *
 * Every tool takes the user id from the LOGGED-IN session, never from the model: a tool cannot look at
 * another user, the whole database or a URL. The model only chooses a tool name and, for one tool, a
 * subscription id, which must be this user's (else NOT_FOUND).
 *
 * Each result is a small JSON object with only the fields the answer needs. A bad request from the
 * model never throws: it gets {"error": "..."} back, and can say it does not know.
 *
 * Not offered yet (§3.5 lists them; they need their data first): get_financial_summary,
 * get_usage_summary, research_plan_options. The model never sees a tool that is not in {@link #NAMES}.
 */
@Component
public class ChatTools {

    public static final String GET_SUBSCRIPTIONS = "get_subscriptions";
    public static final String GET_RENEWAL_CANDIDATES = "get_renewal_candidates";
    public static final String GET_VALUE_ASSESSMENT = "get_value_assessment";
    public static final String GET_RECOMMENDATIONS = "get_recommendations";

    /** The allowlist sent to the AI service as allowed_tools. */
    public static final List<String> NAMES =
            List.of(GET_SUBSCRIPTIONS, GET_RENEWAL_CANDIDATES, GET_VALUE_ASSESSMENT, GET_RECOMMENDATIONS);

    static final int DEFAULT_WITHIN_DAYS = 30;
    static final int MAX_WITHIN_DAYS = 90;

    private final SubscriptionQueryRepository subscriptions;
    private final ValueAssessmentRepository assessments;
    private final PolicyApprovals approvals;
    private final RecommendationQueryRepository recommendations;
    private final UserRepository users;
    private final Clock clock;

    public ChatTools(SubscriptionQueryRepository subscriptions, ValueAssessmentRepository assessments,
            PolicyApprovals approvals, RecommendationQueryRepository recommendations, UserRepository users,
            Clock clock) {
        this.subscriptions = subscriptions;
        this.assessments = assessments;
        this.approvals = approvals;
        this.recommendations = recommendations;
        this.users = users;
        this.clock = clock;
    }

    /** Runs one tool for this user. Unknown tools and bad arguments give {"error": ...}, never an exception. */
    public Map<String, Object> run(UUID userId, String name, Map<String, Object> arguments) {
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        return switch (name) {
            case GET_SUBSCRIPTIONS -> Map.of("subscriptions", all(userId).stream().map(ChatTools::card).toList());
            case GET_RENEWAL_CANDIDATES -> renewals(userId, args.get("within_days"));
            case GET_VALUE_ASSESSMENT -> valueAssessment(userId, args.get("subscription_id"));
            case GET_RECOMMENDATIONS -> Map.of("recommendations",
                    recommendations.findPresented(userId).stream().map(ChatTools::suggestion).toList());
            default -> error("UNKNOWN_TOOL");
        };
    }

    private List<SubscriptionView> all(UUID userId) {
        return subscriptions.findAll(userId, today(userId));
    }

    private LocalDate today(UUID userId) {
        return LocalDate.now(clock.withZone(users.timeZone(userId)));
    }

    private Map<String, Object> renewals(UUID userId, Object withinDays) {
        int days = DEFAULT_WITHIN_DAYS;
        if (withinDays != null) {
            if (!(withinDays instanceof Integer n) || n < 1 || n > MAX_WITHIN_DAYS) {
                return error("within_days must be a whole number from 1 to " + MAX_WITHIN_DAYS);
            }
            days = n;
        }
        LocalDate today = today(userId);
        LocalDate until = today.plusDays(days);
        List<Map<String, Object>> due = all(userId).stream()
                .filter(s -> s.nextRenewal() != null && !s.nextRenewal().isBefore(today) && !s.nextRenewal().isAfter(until))
                .sorted(Comparator.comparing(SubscriptionView::nextRenewal))
                .map(ChatTools::card)
                .toList();
        return map("today", today.toString(), "withinDays", days, "renewals", due);
    }

    private Map<String, Object> valueAssessment(UUID userId, Object subscriptionId) {
        Optional<UUID> id = uuid(subscriptionId);
        if (id.isEmpty()) {
            return error("subscription_id must be an id from get_subscriptions");
        }
        if (subscriptions.findOne(userId, id.get(), today(userId)).isEmpty()) {
            return error("NOT_FOUND"); // another user's id looks exactly like a missing one
        }
        ValueAssessmentView v = assessments.latest(userId, id.get())
                .map(row -> ValueAssessmentView.from(row, approvals.approvedVersions()))
                .orElse(ValueAssessmentView.notAssessed(id.get()));
        if (v.withheldReason() != null) {
            // The model must not see a draft label: it would repeat it as if it were approved (§19.9).
            return map("subscriptionId", id.get().toString(), "assessment", null, "withheld", v.withheldReason());
        }
        return map("subscriptionId", id.get().toString(),
                "assessment", map("level", v.level(), "evidenceQuality", v.evidenceQuality(),
                        "provisional", v.provisional(), "usageMissing", v.usageMissing(), "reasons", v.reasons(),
                        "policyVersion", v.policyVersion(), "assessedAt", str(v.assessedAt())));
    }

    private static Map<String, Object> card(SubscriptionView s) {
        return map("id", s.id().toString(),
                "merchant", s.merchant(),
                "plan", s.plan(),
                "price", s.price() == null ? null
                        : map("amount", s.price().amount(), "currency", s.price().currency(),
                                "billingCycle", s.price().billingCycle()),
                "monthlyEquivalent", s.monthlyEquivalent() == null ? null
                        : map("amount", s.monthlyEquivalent().amount(), "currency", s.monthlyEquivalent().currency()),
                "nextRenewal", str(s.nextRenewal()),
                "nextRenewalBasis", s.nextRenewalBasis(),
                "state", s.state(),
                "usageCoverage", s.usageCoverage());
    }

    private static Map<String, Object> suggestion(RecommendationView r) {
        return map("id", r.id().toString(), "subscriptionId", r.subscriptionId().toString(), "merchant", r.merchant(),
                "action", r.action(), "explanation", r.explanation());
    }

    private static Optional<UUID> uuid(Object value) {
        if (!(value instanceof String s)) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(s.strip()));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Map<String, Object> error(String code) {
        return Map.of("error", code);
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }

    /** A JSON object that may hold nulls (Map.of refuses them), in the given key order. */
    private static Map<String, Object> map(Object... keysAndValues) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            m.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return m;
    }
}
