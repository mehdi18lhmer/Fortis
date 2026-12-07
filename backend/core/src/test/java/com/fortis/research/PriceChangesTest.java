package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Made-up prices. A change is reported only when it is like for like and certain. */
class PriceChangesTest {

    private static final Instant BEFORE = Instant.parse("2026-11-30T05:00:00Z");
    private static final Instant AFTER = Instant.parse("2026-12-07T05:00:00Z");

    private static PriceCheckView.OfficialPrice price(String plan, String amount, String currency, String cycle, String tax,
            Instant at) {
        return new PriceCheckView.OfficialPrice(plan, amount, currency, cycle, tax, "https://www.netflix.com/ma/plans",
                "www.netflix.com", at, false);
    }

    private static PriceCheckView.OfficialPrice before(String plan, String amount) {
        return price(plan, amount, "MAD", "MONTHLY", "UNKNOWN", BEFORE);
    }

    private static PriceCheckView.OfficialPrice after(String plan, String amount) {
        return price(plan, amount, "MAD", "MONTHLY", "UNKNOWN", AFTER);
    }

    @Test
    void aNewAmountForTheSamePlanIsAChangeWithBothPricesSourceAndDates() {
        var changes = PriceChanges.between(List.of(before("Standard", "65"), before("Premium", "95")),
                List.of(after("Standard", "75.00"), after("Premium", "95.00")), "netflix");
        assertThat(changes).hasSize(1);
        var c = changes.get(0);
        assertThat(c.plan()).isEqualTo("Standard");
        assertThat(c.oldAmount()).isEqualTo("65");
        assertThat(c.newAmount()).isEqualTo("75.00");
        assertThat(c.increase()).isTrue();
        assertThat(c.newSourceDomain()).isEqualTo("www.netflix.com");
        assertThat(c.oldRetrievedAt()).isEqualTo(BEFORE);
        assertThat(c.newRetrievedAt()).isEqualTo(AFTER);
    }

    @Test
    void theSameAmountWrittenDifferentlyIsNoChange() {
        assertThat(PriceChanges.between(List.of(before("Standard", "65")), List.of(after("Standard", "65.00")), "netflix"))
                .isEmpty();
    }

    @Test
    void planNamesAreComparedOnTheirWordsSoTheProviderNameAndCaseDoNotMatter() {
        var changes = PriceChanges.between(List.of(before("Netflix Standard", "65")), List.of(after("standard", "60")),
                "netflix");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).increase()).isFalse();
    }

    @Test
    void anotherCurrencyOrBillingCycleIsNeverComparedWithThisOne() {
        var yearly = price("Standard", "700", "MAD", "ANNUAL", "UNKNOWN", AFTER);
        var euros = price("Standard", "9.99", "EUR", "MONTHLY", "UNKNOWN", AFTER);
        assertThat(PriceChanges.between(List.of(before("Standard", "65")), List.of(yearly, euros), "netflix")).isEmpty();
    }

    @Test
    void withTaxAgainstWithoutTaxIsNotAPriceChange() {
        var old = price("Standard", "65", "MAD", "MONTHLY", "INCLUDED", BEFORE);
        var now = price("Standard", "54.17", "MAD", "MONTHLY", "EXCLUDED", AFTER);
        assertThat(PriceChanges.between(List.of(old), List.of(now), "netflix")).isEmpty();
    }

    @Test
    void aPlanSeenInOnlyOneCheckIsNotAChange() {
        assertThat(PriceChanges.between(List.of(before("Standard", "65")), List.of(after("Premium", "95")), "netflix"))
                .isEmpty();
        assertThat(PriceChanges.between(List.of(), List.of(after("Standard", "75")), "netflix")).isEmpty();
    }

    @Test
    void twoAmountsForOnePlanInACheckAreNotCertainSoNothingIsReported() {
        // A promotion next to the normal price, or two pages: Fortis cannot tell which one changed.
        assertThat(PriceChanges.between(List.of(before("Standard", "65")),
                List.of(after("Standard", "75"), after("Standard", "39")), "netflix")).isEmpty();
        assertThat(PriceChanges.between(List.of(before("Standard", "65"), before("Standard", "39")),
                List.of(after("Standard", "75")), "netflix")).isEmpty();
    }

    @Test
    void aCheckThatMissedThePlanNeitherHidesNorInventsAChange() {
        // Newest first: last week's check did not see Standard (page did not load), the one before did.
        List<List<PriceCheckView.OfficialPrice>> earlier = List.of(List.of(before("Premium", "95")),
                List.of(price("Standard", "65", "MAD", "MONTHLY", "UNKNOWN", Instant.parse("2026-11-23T05:00:00Z"))));
        var changes = PriceChanges.since(earlier, List.of(after("Standard", "75"), after("Premium", "95")), "netflix");
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0).oldAmount()).isEqualTo("65");
        assertThat(changes.get(0).oldRetrievedAt()).isEqualTo(Instant.parse("2026-11-23T05:00:00Z"));
    }

    @Test
    void theNewestEarlierCheckThatSawThePlanWinsEvenIfAnOlderOneDiffers() {
        // 60 three weeks ago, 75 last week, 75 now: the change was already reported last week.
        List<List<PriceCheckView.OfficialPrice>> earlier = List.of(List.of(before("Standard", "75")),
                List.of(before("Standard", "60")));
        assertThat(PriceChanges.since(earlier, List.of(after("Standard", "75")), "netflix")).isEmpty();
    }

    @Test
    void anUncertainEarlierCheckStopsTheSearchForThatPlan() {
        List<List<PriceCheckView.OfficialPrice>> earlier = List.of(
                List.of(before("Standard", "65"), before("Standard", "39")), List.of(before("Standard", "60")));
        assertThat(PriceChanges.since(earlier, List.of(after("Standard", "75")), "netflix")).isEmpty();
    }

    @Test
    void theNoticeStatesTheListedPriceWithSourceAndDatesAndNeverTheBill() {
        var change = PriceChanges.between(List.of(before("Standard", "65")), List.of(after("Standard", "75")), "netflix")
                .get(0);
        var lookup = new ResearchRepository.Lookup(java.util.UUID.randomUUID(), "netflix", "Netflix", "MA", "COMPLETED",
                AFTER, AFTER, 1, 1, "official-domains-v1-draft", null);
        assertThat(PriceChangeNotifier.title(change)).isEqualTo("Official price went up");
        assertThat(PriceChangeNotifier.body(lookup, change)).isEqualTo(
                "Netflix changed the official price of Standard (monthly) in Morocco: 65.00 MAD → 75.00 MAD. "
                        + "Source: www.netflix.com, checked 2026-12-07 (before: 2026-11-30). "
                        + "This is the price on Netflix's site; your own bill may differ.");
    }
}
