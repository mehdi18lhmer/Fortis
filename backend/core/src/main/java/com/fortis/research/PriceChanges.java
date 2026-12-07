package com.fortis.research;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Did a provider change an official price between two checks? Deterministic, no model (ARCHITECTURE.md §8,
 * §19.11). It compares the VERIFIED prices read on the provider's own site by two Research Agent lookups for the
 * same provider and country, and reports a change only when it is like for like:
 * <ul>
 *   <li>the same plan (same plan words, see {@link PriceComparison#words}), the same currency and the same
 *       billing cycle;</li>
 *   <li>one single price for that plan in each check: if a check shows two different amounts for it (a promotion,
 *       a second page), the change is not certain, so nothing is reported;</li>
 *   <li>the same tax treatment, or one of them unknown: a price "with tax" against one "without tax" is not
 *       a price change;</li>
 *   <li>a different amount.</li>
 * </ul>
 * A plan seen in only one of the checks is not a change (a search can miss a plan). The result keeps both
 * prices with their source page and check date, so every change can be traced (§19.11).
 */
public final class PriceChanges {

    private PriceChanges() {
    }

    /** One official price change, old and new, each with where and when it was read. */
    public record Change(String plan, String currency, String billingCycle, String oldAmount, String newAmount,
            String oldSourceUrl, Instant oldRetrievedAt, String newSourceUrl, String newSourceDomain, Instant newRetrievedAt) {

        boolean increase() {
            return new BigDecimal(newAmount).compareTo(new BigDecimal(oldAmount)) > 0;
        }
    }

    private record Key(Set<String> plan, String currency, String billingCycle) {
    }

    /** Compares the newest check with the one just before it. */
    public static List<Change> between(List<PriceCheckView.OfficialPrice> before, List<PriceCheckView.OfficialPrice> after,
            String providerKey) {
        return since(List.of(before), after, providerKey);
    }

    /**
     * Compares the newest check with earlier ones, {@code earlier} newest first. Each plan is compared with the
     * most recent earlier check that saw it, so a check that missed a plan (a page that did not load) neither
     * hides a later change nor creates one. An earlier check that saw two amounts for the plan stops the search
     * for that plan: its price then is not certain.
     */
    public static List<Change> since(List<List<PriceCheckView.OfficialPrice>> earlier, List<PriceCheckView.OfficialPrice> after,
            String providerKey) {
        Map<Key, PriceCheckView.OfficialPrice> old = new LinkedHashMap<>();
        Set<Key> settled = new HashSet<>();
        for (List<PriceCheckView.OfficialPrice> check : earlier) {
            Prices prices = single(check, providerKey);
            prices.ambiguous().forEach(key -> {
                if (settled.add(key)) {
                    old.remove(key);
                }
            });
            prices.byKey().forEach((key, price) -> {
                if (settled.add(key)) {
                    old.put(key, price);
                }
            });
        }
        List<Change> changes = new ArrayList<>();
        single(after, providerKey).byKey().forEach((key, current) -> {
            PriceCheckView.OfficialPrice previous = old.get(key);
            if (previous == null || !sameTax(previous.taxTreatment(), current.taxTreatment())) {
                return;
            }
            if (new BigDecimal(previous.amount()).compareTo(new BigDecimal(current.amount())) != 0) {
                changes.add(new Change(current.plan(), current.currency(), current.billingCycle(), previous.amount(),
                        current.amount(), previous.sourceUrl(), previous.retrievedAt(), current.sourceUrl(),
                        current.sourceDomain(), current.retrievedAt()));
            }
        });
        return List.copyOf(changes);
    }

    private record Prices(Map<Key, PriceCheckView.OfficialPrice> byKey, Set<Key> ambiguous) {
    }

    /** The one price per plan/currency/cycle; a key with two different amounts is left out (not certain). */
    private static Prices single(List<PriceCheckView.OfficialPrice> prices, String providerKey) {
        Map<Key, PriceCheckView.OfficialPrice> byKey = new LinkedHashMap<>();
        Set<Key> ambiguous = new HashSet<>();
        for (PriceCheckView.OfficialPrice p : prices) {
            Set<String> words = PriceComparison.words(p.plan(), providerKey);
            if (words.isEmpty() || p.amount() == null || p.currency() == null || p.billingCycle() == null) {
                continue;
            }
            Key key = new Key(words, p.currency(), p.billingCycle());
            PriceCheckView.OfficialPrice seen = byKey.putIfAbsent(key, p);
            if (seen != null && new BigDecimal(seen.amount()).compareTo(new BigDecimal(p.amount())) != 0) {
                ambiguous.add(key);
            }
        }
        ambiguous.forEach(byKey::remove);
        return new Prices(byKey, ambiguous);
    }

    private static boolean sameTax(String a, String b) {
        return "UNKNOWN".equals(a) || "UNKNOWN".equals(b) || a == null || b == null || Objects.equals(a, b);
    }
}
