package com.fortis.subscriptions;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Finds subscriptions that may do the same job (ARCHITECTURE.md §1 "possible duplicate plans"). Deterministic
 * and pure: no model, no database, no clock.
 *
 * <p>Two kinds:
 * <ul>
 *   <li>{@link #SAME_SERVICE}: two or more plans of the same service (e.g. two Netflix subscriptions).</li>
 *   <li>{@link #SAME_JOB}: different services in the same {@link ServiceCategories} category (e.g. Spotify and
 *       Apple Music). Each service is counted once, so "Spotify + Spotify + Deezer" is one SAME_SERVICE group and
 *       one SAME_JOB group.</li>
 * </ul>
 * Cancelled or expired subscriptions never count. An overlap is only "possible": Fortis cannot see whether
 * someone else in the family uses one of them, so it never says the user pays twice or should cancel (§19.10).
 * Totals are per currency, added exactly, never converted; an unknown amount stays unknown (§19.6, §19.8).
 */
public final class Overlaps {

    public static final String SAME_SERVICE = "SAME_SERVICE";
    public static final String SAME_JOB = "SAME_JOB";

    private static final Set<String> ENDED = Set.of("CANCELLED_CONFIRMED", "EXPIRED");

    private Overlaps() {
    }

    /** One subscription in a group. {@code monthly} is null when its monthly amount is unknown. */
    public record Member(UUID subscriptionId, String merchant, String plan, String monthly, String currency) {
    }

    /**
     * @param category      the shared category (SAME_JOB), or the category of the service if known (SAME_SERVICE)
     * @param job           plain words for the category ("music streaming"), null if unknown
     * @param monthlyTotals one entry per currency: {currency, monthly}; only members with a known amount
     * @param totalComplete false when a member's monthly amount is unknown, so the totals are a minimum
     * @param key           stable identity of the group (kind + category + sorted subscription ids), for dedup
     */
    public record Overlap(String kind, String category, String job, List<Member> members,
            List<Map<String, String>> monthlyTotals, boolean totalComplete, String key) {
    }

    public static List<Overlap> find(List<SubscriptionView> subscriptions) {
        List<SubscriptionView> active = subscriptions.stream()
                .filter(s -> s.state() == null || !ENDED.contains(s.state()))
                .filter(s -> !ServiceCategories.key(s.merchant()).isEmpty())
                .sorted(Comparator.comparing((SubscriptionView s) -> ServiceCategories.key(s.merchant()))
                        .thenComparing(s -> s.id().toString()))
                .toList();
        List<Overlap> found = new ArrayList<>();

        Map<String, List<SubscriptionView>> byService = new TreeMap<>();
        for (SubscriptionView s : active) {
            byService.computeIfAbsent(ServiceCategories.key(s.merchant()), k -> new ArrayList<>()).add(s);
        }
        byService.values().stream().filter(group -> group.size() >= 2).forEach(group -> {
            String category = ServiceCategories.categoryOf(group.get(0).merchant()).orElse(null);
            found.add(overlap(SAME_SERVICE, category, group));
        });

        // One representative per service (its first plan), grouped by category.
        Map<String, List<SubscriptionView>> byCategory = new TreeMap<>();
        for (List<SubscriptionView> plans : byService.values()) {
            SubscriptionView first = plans.get(0);
            ServiceCategories.categoryOf(first.merchant())
                    .ifPresent(category -> byCategory.computeIfAbsent(category, c -> new ArrayList<>()).addAll(plans));
        }
        byCategory.forEach((category, members) -> {
            long services = members.stream().map(s -> ServiceCategories.key(s.merchant())).distinct().count();
            if (services >= 2) {
                found.add(overlap(SAME_JOB, category, members));
            }
        });
        return List.copyOf(found);
    }

    /** Notification title (English; the app shows the stored text as is). */
    public static String title(Overlap o) {
        return SAME_SERVICE.equals(o.kind()) ? "Possible duplicate plan" : "Possible overlap";
    }

    /**
     * Notification text: what overlaps and what they cost together, never advice to cancel. Example:
     * "Spotify and Deezer both do music streaming. Together: 129.99 MAD a month. Open Fortis to review them."
     */
    public static String body(Overlap o) {
        List<String> names = o.members().stream().map(Member::merchant).distinct().toList();
        String what = SAME_SERVICE.equals(o.kind())
                ? "You may have " + o.members().size() + " " + displayName(names) + " subscriptions."
                : list(names) + (names.size() == 2 ? " both do " : " all do ") + o.job() + ".";
        String total = o.monthlyTotals().stream()
                .map(t -> t.get("monthly") + " " + t.get("currency"))
                .collect(Collectors.joining(" + "));
        String together = total.isEmpty() ? ""
                : " Together: " + (o.totalComplete() ? "" : "at least ") + total + " a month.";
        return what + together + " Open Fortis to review them.";
    }

    /**
     * One name for several spellings of the same service ("Netflix" and "netflix"). Members are ordered partly by
     * their random id, so taking the first one would change from run to run: prefer a capitalized spelling, then the
     * alphabetical first.
     */
    static String displayName(List<String> names) {
        return names.stream()
                .min(Comparator.comparing((String n) -> n.equals(n.toLowerCase(java.util.Locale.ROOT)))
                        .thenComparing(Comparator.naturalOrder()))
                .orElse("");
    }

    private static String list(List<String> names) {
        if (names.size() <= 1) {
            return String.join("", names);
        }
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    private static Overlap overlap(String kind, String category, List<SubscriptionView> subs) {
        List<Member> members = subs.stream().map(Overlaps::member).toList();
        Map<String, BigDecimal> totals = new TreeMap<>();
        boolean complete = true;
        for (Member m : members) {
            BigDecimal amount = decimal(m.monthly());
            if (amount == null || m.currency() == null) {
                complete = false;
                continue;
            }
            totals.merge(m.currency(), amount, BigDecimal::add);
        }
        List<Map<String, String>> monthlyTotals = totals.entrySet().stream()
                .map(e -> {
                    Map<String, String> total = new LinkedHashMap<>();
                    total.put("currency", e.getKey());
                    total.put("monthly", e.getValue().setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString());
                    return total;
                })
                .toList();
        String ids = subs.stream().map(s -> s.id().toString()).sorted().collect(Collectors.joining(","));
        String key = kind + ":" + (category == null ? "-" : category) + ":" + ids;
        return new Overlap(kind, category, category == null ? null : ServiceCategories.job(category), members,
                monthlyTotals, complete, key);
    }

    private static Member member(SubscriptionView s) {
        SubscriptionView.Amount monthly = s.monthlyEquivalent();
        boolean known = monthly != null && monthly.currency() != null && decimal(monthly.amount()) != null;
        return new Member(s.id(), s.merchant(), s.plan(), known ? monthly.amount() : null, known ? monthly.currency() : null);
    }

    private static BigDecimal decimal(String value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
