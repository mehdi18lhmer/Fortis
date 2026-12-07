package com.fortis.research;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic: which official plan is the user's, and how their price compares (no LLM, §10).
 *
 * Plan names are matched on their words, accents and case ignored, with a few same-meaning words in
 * English, French and Arabic ("Personnel" = "Individual", "Famille" = "Family"). A match must be
 * unique; "Premium" against "Premium Individual" and "Premium Duo" matches nothing rather than guess.
 */
public final class PriceComparison {

    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("individual", "individual"), Map.entry("individuel", "individual"),
            Map.entry("personnel", "individual"), Map.entry("personal", "individual"), Map.entry("solo", "individual"),
            Map.entry("فردي", "individual"),
            Map.entry("family", "family"), Map.entry("famille", "family"), Map.entry("familial", "family"),
            Map.entry("عائلي", "family"),
            Map.entry("student", "student"), Map.entry("students", "student"), Map.entry("etudiant", "student"),
            Map.entry("etudiants", "student"), Map.entry("طالب", "student"), Map.entry("طلاب", "student"),
            Map.entry("basic", "basic"), Map.entry("basique", "basic"), Map.entry("base", "basic"));

    private static final Set<String> NOISE = Set.of("plan", "plans", "subscription", "abonnement", "offre", "forfait",
            "formule", "the", "le", "la", "de", "du", "monthly", "mensuel", "annual", "annuel", "yearly", "month", "mois");

    private PriceComparison() {
    }

    /** The words that identify a plan; the provider's own name is ignored ("Spotify Premium" = "Premium"). */
    static Set<String> words(String plan, String providerKey) {
        if (plan == null) {
            return Set.of();
        }
        String plain = Normalizer.normalize(plan.toLowerCase(java.util.Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        Set<String> words = new LinkedHashSet<>();
        for (String word : plain.split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty() || NOISE.contains(word) || word.equals(providerKey)) {
                continue;
            }
            words.add(SYNONYMS.getOrDefault(word, word));
        }
        return words;
    }

    /** Index in {@code prices} of the user's plan, or -1 when no single plan matches. */
    static int matchPlan(String yourPlan, String yourCurrency, String yourCycle, List<PriceCheckView.OfficialPrice> prices,
            String providerKey) {
        Set<String> mine = words(yourPlan, providerKey);
        if (mine.isEmpty()) {
            return -1;
        }
        List<Integer> exact = new ArrayList<>();
        List<Integer> wider = new ArrayList<>();
        for (int i = 0; i < prices.size(); i++) {
            Set<String> theirs = words(prices.get(i).plan(), providerKey);
            if (theirs.equals(mine)) {
                exact.add(i);
            } else if (theirs.containsAll(mine)) {
                wider.add(i);
            }
        }
        List<Integer> candidates = exact.isEmpty() ? wider : exact;
        if (candidates.size() > 1) {
            // The same plan can be listed monthly and yearly: keep the one billed like the user's.
            List<Integer> sameTerms = candidates.stream()
                    .filter(i -> prices.get(i).currency().equals(yourCurrency) && prices.get(i).billingCycle().equals(yourCycle))
                    .toList();
            Set<Set<String>> distinctPlans = new LinkedHashSet<>();
            candidates.forEach(i -> distinctPlans.add(words(prices.get(i).plan(), providerKey)));
            if (distinctPlans.size() > 1) {
                return -1; // several different plans fit: do not guess
            }
            candidates = sameTerms.isEmpty() ? candidates.subList(0, 1) : sameTerms.subList(0, 1);
        }
        return candidates.size() == 1 ? candidates.get(0) : -1;
    }

    /** The comparison, or null when there is no verified price at all. */
    static PriceCheckView.Comparison compare(String yourPlan, BigDecimal yourAmount, String yourCurrency, String yourCycle,
            List<PriceCheckView.OfficialPrice> prices, int matched) {
        if (prices.isEmpty()) {
            return null;
        }
        String amount = yourAmount == null ? null : plain(yourAmount);
        if (matched < 0) {
            return new PriceCheckView.Comparison("NO_MATCHING_PLAN", yourPlan, amount, yourCurrency, yourCycle, null, null, null);
        }
        PriceCheckView.OfficialPrice official = prices.get(matched);
        if (yourAmount == null || yourCurrency == null || yourCycle == null) {
            return new PriceCheckView.Comparison("YOUR_PRICE_UNKNOWN", yourPlan, amount, yourCurrency, yourCycle,
                    official.plan(), official.amount(), null);
        }
        if (!official.currency().equals(yourCurrency) || !official.billingCycle().equals(yourCycle)) {
            return new PriceCheckView.Comparison("NOT_COMPARABLE", yourPlan, amount, yourCurrency, yourCycle,
                    official.plan(), official.amount(), null);
        }
        BigDecimal difference = yourAmount.subtract(new BigDecimal(official.amount()));
        String result = difference.signum() == 0 ? "SAME" : difference.signum() > 0 ? "YOU_PAY_MORE" : "YOU_PAY_LESS";
        return new PriceCheckView.Comparison(result, yourPlan, amount, yourCurrency, yourCycle, official.plan(),
                official.amount(), plain(difference.abs()));
    }

    static String plain(BigDecimal value) {
        BigDecimal scaled = value.setScale(2, java.math.RoundingMode.HALF_UP);
        return scaled.stripTrailingZeros().scale() <= 0 ? scaled.setScale(0).toPlainString() : scaled.toPlainString();
    }
}
