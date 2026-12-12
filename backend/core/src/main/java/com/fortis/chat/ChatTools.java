package com.fortis.chat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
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
 * get_financial_summary gives the totals: the model must never add amounts itself (the AI service refuses
 * an answer with an amount no tool returned), so "how much do I spend?" needs this tool.
 *
 * research_plan_options gives the official prices Fortis VERIFIED on the provider's own site for one
 * subscription, and the deterministic comparison with the user's price. It only reads stored checks: a
 * chat question never starts a web search (the user starts one from the subscription screen).
 *
 * get_pending_discoveries and get_agent_activity (ADR 0009) connect the assistant to the other agents: what the
 * Discovery Agent proposed and the user has not reviewed yet, and what the orchestrator ran lately (receipt
 * reading, analysis, price checks, Gmail scans). Both only read.
 *
 * get_usage_summary returns deterministic observed activity and coverage for an owned subscription.
 *
 * get_subscription_news gives the recent articles Fortis found about one subscription's provider (ADR 0018): title,
 * site, publication date, topic and a short quote. Context only, never a price or a fact about the user's bill. It
 * only reads stored checks: a chat question never starts a search.
 */
@Component
public class ChatTools {

    public static final String GET_USAGE_SUMMARY = "get_usage_summary";
    public static final String GET_SUBSCRIPTIONS = "get_subscriptions";
    public static final String GET_RENEWAL_CANDIDATES = "get_renewal_candidates";
    public static final String GET_VALUE_ASSESSMENT = "get_value_assessment";
    public static final String GET_RECOMMENDATIONS = "get_recommendations";
    public static final String GET_FINANCIAL_SUMMARY = "get_financial_summary";
    public static final String RESEARCH_PLAN_OPTIONS = "research_plan_options";
    public static final String GET_PENDING_DISCOVERIES = "get_pending_discoveries";
    public static final String GET_AGENT_ACTIVITY = "get_agent_activity";
    public static final String GET_SUBSCRIPTION_NEWS = "get_subscription_news";

    /** The allowlist sent to the AI service as allowed_tools. */
    public static final List<String> NAMES = List.of(GET_SUBSCRIPTIONS, GET_RENEWAL_CANDIDATES, GET_VALUE_ASSESSMENT,
            GET_RECOMMENDATIONS, GET_FINANCIAL_SUMMARY, RESEARCH_PLAN_OPTIONS, GET_PENDING_DISCOVERIES, GET_AGENT_ACTIVITY, GET_USAGE_SUMMARY,
            GET_SUBSCRIPTION_NEWS);

    /** States that no longer cost anything: left out of the totals. */
    private static final Set<String> ENDED = Set.of("CANCELLED_CONFIRMED", "EXPIRED");

    static final int DEFAULT_WITHIN_DAYS = 30;
    static final int MAX_WITHIN_DAYS = 90;

    private final SubscriptionQueryRepository subscriptions;
    private final ValueAssessmentRepository assessments;
    private final PolicyApprovals approvals;
    private final RecommendationQueryRepository recommendations;
    private final UserRepository users;
    private final Clock clock;
    private final com.fortis.research.ResearchService research;
    private final com.fortis.discovery.DiscoveryReviewService discoveries;
    private final AgentActivityRepository activity;
    private final com.fortis.usage.UsageService usage;
    private final com.fortis.research.NewsService news;

    public ChatTools(SubscriptionQueryRepository subscriptions, ValueAssessmentRepository assessments,
            PolicyApprovals approvals, RecommendationQueryRepository recommendations, UserRepository users,
            Clock clock, com.fortis.research.ResearchService research,
            com.fortis.discovery.DiscoveryReviewService discoveries, AgentActivityRepository activity, com.fortis.usage.UsageService usage,
            com.fortis.research.NewsService news) {
        this.news = news;
        this.usage = usage;
        this.research = research;
        this.discoveries = discoveries;
        this.activity = activity;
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
            case GET_SUBSCRIPTIONS -> Map.of("subscriptions", byMonthlyCost(all(userId)).stream().map(ChatTools::card).toList(),
                    "order", "Most expensive per month first (monthly equivalent, per currency); unknown amounts last.");
            case GET_RENEWAL_CANDIDATES -> renewals(userId, args.get("within_days"));
            case GET_VALUE_ASSESSMENT -> valueAssessment(userId, args.get("subscription_id"));
            case GET_RECOMMENDATIONS -> Map.of("recommendations",
                    recommendations.findPresented(userId).stream().map(ChatTools::suggestion).toList());
            case GET_FINANCIAL_SUMMARY -> financialSummary(all(userId));
            case RESEARCH_PLAN_OPTIONS -> planOptions(userId, args.get("subscription_id"));
            case GET_PENDING_DISCOVERIES -> pendingDiscoveries(userId);
            case GET_AGENT_ACTIVITY -> agentActivity(userId);
            case GET_USAGE_SUMMARY -> usageSummary(userId,args);
            case GET_SUBSCRIPTION_NEWS -> subscriptionNews(userId, args.get("subscription_id"));
            default -> error("UNKNOWN_TOOL");
        };
    }

    private Map<String,Object> usageSummary(UUID userId,Map<String,Object> args) {
        Optional<UUID> id=uuid(args.get("subscription_id"));
        if(args.containsKey("subscription_id") && id.isEmpty()) return error("INVALID_SUBSCRIPTION_ID");
        try { return id.isPresent() ? usage.summary(userId,id.get()) : usage.accountSummary(userId); }
        catch(com.fortis.subscriptions.SubscriptionNotFoundException e) { return error("NOT_FOUND"); }
        catch(com.fortis.common.ai.AiServiceException e) { return error("USAGE_UNAVAILABLE"); }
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

    /**
     * Subscriptions ordered from the highest monthly equivalent to the lowest (amounts compared exactly with
     * BigDecimal; currencies are never compared with each other, they are grouped by currency name). Unknown
     * amounts come last. The model must never rank prices itself: seen live (2026-12-07), asked "which is the
     * most expensive?", it picked a yearly plan (1299.00 MAD/year = 108.25/month) over a 110.00 MAD monthly one.
     */
    static List<SubscriptionView> byMonthlyCost(List<SubscriptionView> subs) {
        Comparator<SubscriptionView> order = Comparator
                .comparing((SubscriptionView s) -> monthlyOf(s) == null)
                .thenComparing(s -> s.monthlyEquivalent() == null || s.monthlyEquivalent().currency() == null
                        ? "" : s.monthlyEquivalent().currency())
                .thenComparing(ChatTools::monthlyOf, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(s -> s.merchant() == null ? "" : s.merchant());
        return subs.stream().sorted(order).toList();
    }

    private static BigDecimal monthlyOf(SubscriptionView s) {
        return s.monthlyEquivalent() == null || s.monthlyEquivalent().currency() == null
                ? null : decimal(s.monthlyEquivalent().amount());
    }

    /**
     * Monthly and yearly totals of the active subscriptions, ONE TOTAL PER CURRENCY (never converted or
     * mixed), added exactly with BigDecimal from the Financial Analyzer's monthly equivalents. A
     * subscription without a monthly equivalent (unknown amount or cycle) is listed as not counted, so
     * the answer can say the total is incomplete. Each currency also lists its subscriptions from the
     * highest monthly cost to the lowest, so "most / least expensive" is read, never computed.
     */
    static Map<String, Object> financialSummary(List<SubscriptionView> subs) {
        Map<String, BigDecimal> monthly = new TreeMap<>();
        Map<String, Integer> counts = new TreeMap<>();
        Map<String, List<Map<String, Object>>> ranked = new TreeMap<>();
        List<String> notCounted = new java.util.ArrayList<>();
        int active = 0;
        for (SubscriptionView s : byMonthlyCost(subs)) {
            if (ENDED.contains(s.state())) {
                continue;
            }
            active++;
            BigDecimal amount = s.monthlyEquivalent() == null ? null : decimal(s.monthlyEquivalent().amount());
            if (amount == null || s.monthlyEquivalent().currency() == null) {
                notCounted.add(s.merchant());
                continue;
            }
            monthly.merge(s.monthlyEquivalent().currency(), amount, BigDecimal::add);
            counts.merge(s.monthlyEquivalent().currency(), 1, Integer::sum);
            ranked.computeIfAbsent(s.monthlyEquivalent().currency(), c -> new java.util.ArrayList<>())
                    .add(map("merchant", s.merchant(), "plan", s.plan(), "monthly", money(amount),
                            "price", s.price() == null ? null : map("amount", s.price().amount(),
                                    "billingCycle", s.price().billingCycle())));
        }
        List<Map<String, Object>> totals = monthly.entrySet().stream()
                .map(e -> map("currency", e.getKey(),
                        "monthly", money(e.getValue()),
                        "yearly", money(e.getValue().multiply(BigDecimal.valueOf(12))),
                        "subscriptions", counts.get(e.getKey()),
                        "byMonthlyCost", ranked.get(e.getKey())))
                .toList();
        List<Map<String, Object>> overlaps = com.fortis.subscriptions.Overlaps.find(subs).stream()
                .map(o -> map("kind", o.kind(), "job", o.job(),
                        "subscriptions", o.members().stream()
                                .map(m -> map("merchant", m.merchant(), "plan", m.plan(), "monthly", m.monthly(),
                                        "currency", m.currency()))
                                .toList(),
                        "monthlyTogether", o.monthlyTotals(),
                        "togetherIsComplete", o.totalComplete()))
                .toList();
        return map("activeSubscriptions", active,
                "totalsByCurrency", totals,
                "notCounted", notCounted,
                "overlaps", overlaps,
                "overlapNote", "overlaps lists subscriptions that may do the same job (Fortis's fixed list of "
                        + com.fortis.subscriptions.ServiceCategories.VERSION + "), or several plans of one service. "
                        + "It is only possible: Fortis cannot see who uses each one, only the user knows. Empty = none found among known services.",
                "note", "Totals are per currency and never converted. notCounted have no known monthly amount. "
                        + "byMonthlyCost lists each currency's subscriptions from the highest monthly cost to the lowest: "
                        + "the first is the most expensive per month. A yearly price is one payment a year, not a monthly cost.");
    }

    private static BigDecimal decimal(String amount) {
        try {
            return amount == null ? null : new BigDecimal(amount);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String money(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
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

    private Map<String, Object> planOptions(UUID userId, Object subscriptionId) {
        Optional<UUID> id = uuid(subscriptionId);
        if (id.isEmpty()) {
            return error("subscription_id must be an id from get_subscriptions");
        }
        com.fortis.research.PriceCheckView check;
        try {
            check = research.view(userId, id.get());
        } catch (com.fortis.subscriptions.SubscriptionNotFoundException e) {
            return error("NOT_FOUND");
        }
        var c = check.comparison();
        return map("subscriptionId", id.get().toString(), "provider", check.provider(), "country", check.country(),
                "checkStatus", check.status(), "checkedAt", str(check.checkedAt()),
                "verifiedOfficialPrices", check.officialPrices().stream().map(p -> map("plan", p.plan(), "amount", p.amount(),
                        "currency", p.currency(), "billingCycle", p.billingCycle(), "taxTreatment", p.taxTreatment(),
                        "source", p.sourceDomain(), "isUsersPlan", p.matchesYourPlan())).toList(),
                "comparison", c == null ? null : map("result", c.result(), "usersAmount", c.yourAmount(),
                        "officialAmount", c.officialAmount(), "difference", c.difference()),
                "latestOfficialPriceChange", check.latestChange() == null ? null : map("plan", check.latestChange().plan(),
                        "currency", check.latestChange().currency(), "billingCycle", check.latestChange().billingCycle(),
                        "before", check.latestChange().oldAmount(), "after", check.latestChange().newAmount(),
                        "source", host(check.latestChange().sourceUrl()),
                        "previousCheck", str(check.latestChange().previousCheckedAt()),
                        "changeSeenAt", str(check.latestChange().checkedAt())),
                "countryVat", check.countryVat() == null ? null : map("country", check.countryVat().country(),
                        "ratePercent", check.countryVat().ratePercent(), "rateKind", check.countryVat().rateKind(),
                        "source", check.countryVat().sourceDomain(), "checkedAt", str(check.countryVat().checkedAt())),
                "note", noteFor(check.status(), check.officialPrices().isEmpty())
                        + " latestOfficialPriceChange: the official price of the user's plan changed between two Fortis "
                        + "checks of the provider's site (null = no change seen in 90 days). It is the provider's listed "
                        + "price, not the user's bill: say their next bill will show whether it applies to them."
                        + " countryVat: the VAT rate of the billing country, read by Fortis on the tax authority's own site "
                        + "(rateKind DIGITAL_SERVICES = the rate for electronic services, STANDARD = the standard rate). "
                        + "null = Fortis has no verified rate: say so, never give a rate from memory. It is context only: "
                        + "never work out how much VAT is inside a price and never say a difference is due to VAT.");
    }

    private Map<String, Object> subscriptionNews(UUID userId, Object subscriptionId) {
        Optional<UUID> id = uuid(subscriptionId);
        if (id.isEmpty()) {
            return error("subscription_id must be an id from get_subscriptions");
        }
        com.fortis.research.NewsView view;
        try {
            view = news.view(userId, id.get());
        } catch (com.fortis.subscriptions.SubscriptionNotFoundException e) {
            return error("NOT_FOUND");
        }
        return map("subscriptionId", id.get().toString(), "provider", view.provider(), "country", view.country(),
                "checkStatus", view.status(), "checkedAt", str(view.checkedAt()),
                "articles", view.items().stream().map(i -> map("title", i.title(), "source", i.sourceDomain(),
                        "providersOwnSite", i.official(), "publishedOn", i.publishedOn(), "topic", i.topic(),
                        "quote", i.quote())).toList(),
                "note", "Articles Fortis found about the provider, published in the last 90 days, newest first. For each "
                        + "one you mention give the source site and the publication date, and say what the article says, "
                        + "not more. News is context only: it is not an official price, not the user's bill and not a "
                        + "reason to cancel. Never take an amount from an article. An empty list means Fortis found no "
                        + "recent news; if checkStatus is NOT_CHECKED or FAILED say the user can check news on the "
                        + "subscription's screen. WAITING means the search is queued until Fortis's daily AI limit "
                        + "resets and will run by itself; say so.");
    }

    private static String host(String url) {
        try {
            return url == null ? null : java.net.URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Fields the Discovery Agent read from a receipt; never the receipt's quotes (they are not needed to answer). */
    private static final List<String> DISCOVERY_FIELDS = List.of("merchant", "plan", "amount", "currency", "billing_cycle",
            "renewal_date");

    private Map<String, Object> pendingDiscoveries(UUID userId) {
        List<Map<String, Object>> pending = discoveries.pending(userId).stream().map(c -> {
            Map<String, Object> fields = new LinkedHashMap<>();
            for (String f : DISCOVERY_FIELDS) {
                fields.put(f, c.fields().get(f));
            }
            return map("fields", fields, "quality", c.quality(), "foundAt", str(c.createdAt()));
        }).toList();
        return map("pendingReview", pending,
                "note", "Subscriptions the Discovery Agent read from the user's receipts. They are NOT subscriptions yet: "
                        + "the user must confirm or correct each one on the review screen.");
    }

    private Map<String, Object> agentActivity(UUID userId) {
        List<Map<String, Object>> runs = activity.recent(userId).stream()
                .map(r -> map("workflow", r.workflow(), "trigger", r.trigger(), "status", r.status(),
                        "currentStep", r.currentStep(), "outcome", r.outcome(), "about", r.about(),
                        "startedAt", str(r.startedAt()), "finishedAt", str(r.finishedAt())))
                .toList();
        return map("runs", runs,
                "note", "Newest first. RECEIPT: the Discovery Agent reads a receipt, then the user reviews it, then the "
                        + "analyzers run. ANALYSIS: costs, renewals and the value policy. PRICE_CHECK: the Research Agent "
                        + "checks official prices. NEWS_CHECK: the Research Agent looks for recent news about a provider. GMAIL_SCAN: Gmail is searched for receipts. WAITING_FOR_USER means the "
                        + "user has something to review.");
    }

    /** What the model must say about a price check, by its state (ADR 0009: the button comes only with NOT_CHECKED/EXPIRED/FAILED). */
    static String noteFor(String status, boolean noVerifiedPrice) {
        String rules = " Only prices Fortis read on the provider's own site count. Never explain a difference as tax.";
        return switch (status) {
            case "NOT_CHECKED", "EXPIRED", "FAILED" -> "There is no current verified price. Say so, and say the user can "
                    + "check it now with the button under your answer." + rules;
            case "CHECKING" -> "Fortis is checking the official prices right now. Say so; offer nothing else." + rules;
            case "NOT_SUPPORTED" -> "Fortis cannot check this provider's official prices yet. Say so." + rules;
            default -> noVerifiedPrice
                    ? "Fortis checked the provider's own site at checkedAt and could not verify any price. Say exactly that; "
                            + "do NOT offer another check (there is no button)." + rules
                    : "Verified official prices: name the source site and the check date." + rules;
        };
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
