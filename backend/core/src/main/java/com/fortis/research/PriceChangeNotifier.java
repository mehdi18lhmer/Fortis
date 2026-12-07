package com.fortis.research;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fortis.notifications.NotificationRepository;

/**
 * After a Research Agent lookup is stored: did an official price change since the previous verified check, and
 * whose plan is it? (ARCHITECTURE.md §1 "alert on price changes", §8, §19.11.)
 *
 * <p>Called by {@link ResearchWorker} inside the transaction that stores the lookup, so the findings and the
 * notices are saved together or not at all. The change itself is decided by {@link PriceChanges} (deterministic);
 * a user is told only when their subscription matches the changed plan in the same currency and billing cycle
 * ({@link PriceComparison#matchPlan}), so nobody gets a notice about a plan they do not have.
 *
 * <p>The notice states the official price on the provider's site, with source and dates. It never says the
 * user's bill has changed: Fortis has not seen a new bill (§19.7).
 */
@Service
public class PriceChangeNotifier {

    private static final Logger log = LoggerFactory.getLogger(PriceChangeNotifier.class);

    /** How many earlier checks a plan is looked for in (a check can miss a plan whose page did not load). */
    static final int EARLIER_CHECKS = 5;

    private final ResearchRepository research;
    private final NotificationRepository notifications;

    public PriceChangeNotifier(ResearchRepository research, NotificationRepository notifications) {
        this.research = research;
        this.notifications = notifications;
    }

    /** @return how many notices were added */
    public int afterLookup(ResearchRepository.Lookup lookup, Instant now) {
        List<ResearchRepository.Lookup> previous = research.previousVerified(lookup.provider(), lookup.country(),
                lookup.id(), EARLIER_CHECKS);
        if (previous.isEmpty()) {
            return 0; // first verified check: nothing to compare with
        }
        List<PriceChanges.Change> changes = PriceChanges.since(
                previous.stream().map(l -> research.officialVerifiedPrices(l.id())).toList(),
                research.officialVerifiedPrices(lookup.id()), lookup.provider());
        if (changes.isEmpty()) {
            return 0;
        }
        int added = 0;
        for (ResearchRepository.Subscriber sub : research.subscribersOf(lookup.provider())) {
            if (!ResearchService.providerKey(sub.merchant()).equals(lookup.provider())) {
                continue;
            }
            for (PriceChanges.Change change : changes) {
                if (!change.currency().equals(sub.currency()) || !change.billingCycle().equals(sub.billingCycle())) {
                    continue; // not like for like with this subscription
                }
                List<PriceCheckView.OfficialPrice> one = List.of(new PriceCheckView.OfficialPrice(change.plan(),
                        change.newAmount(), change.currency(), change.billingCycle(), null, null, null, null, false));
                if (PriceComparison.matchPlan(sub.plan(), sub.currency(), sub.billingCycle(), one, lookup.provider()) != 0) {
                    continue; // another plan of this provider changed, not this user's
                }
                if (notifications.recordPriceChange(new NotificationRepository.PriceChangeNotice(sub.userId(),
                        sub.subscriptionId(), "price-change:" + lookup.id() + ":" + sub.subscriptionId() + ":"
                                + change.plan().toLowerCase(Locale.ROOT),
                        title(change), body(lookup, change), lookup.id(), lookup.country(), change.plan(),
                        change.currency(), change.billingCycle(), change.oldAmount(), change.newAmount(),
                        change.newSourceUrl(), change.oldRetrievedAt(), change.newRetrievedAt()), now)) {
                    added++;
                }
            }
        }
        log.info("price watch: provider={} country={} changes={} notices={}", lookup.provider(), lookup.country(),
                changes.size(), added);
        return added;
    }

    static String title(PriceChanges.Change change) {
        return change.increase() ? "Official price went up" : "Official price went down";
    }

    /**
     * "Netflix changed the official price of Standard (monthly) in Morocco: 65.00 MAD → 75.00 MAD. Source:
     * netflix.com, checked 2026-12-07 (before: 2026-11-30). This is the price on Netflix's site; your own bill
     * may differ."
     */
    static String body(ResearchRepository.Lookup lookup, PriceChanges.Change change) {
        String country = Locale.of("", lookup.country()).getDisplayCountry(Locale.ENGLISH);
        return "%s changed the official price of %s (%s) in %s: %s %s → %s %s. Source: %s, checked %s (before: %s). "
                .formatted(lookup.providerName(), change.plan(), change.billingCycle().toLowerCase(Locale.ROOT),
                        country.isBlank() ? lookup.country() : country, money(change.oldAmount()), change.currency(),
                        money(change.newAmount()), change.currency(), change.newSourceDomain(), day(change.newRetrievedAt()),
                        day(change.oldRetrievedAt()))
                + "This is the price on " + lookup.providerName() + "'s site; your own bill may differ.";
    }

    private static String money(String amount) {
        return new java.math.BigDecimal(amount).setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    private static String day(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC).toLocalDate().toString();
    }
}
