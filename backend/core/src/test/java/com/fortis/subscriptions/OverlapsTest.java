package com.fortis.subscriptions;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class OverlapsTest {

    private static SubscriptionView sub(String merchant, String plan, String monthly, String currency, String state) {
        return new SubscriptionView(UUID.randomUUID(), merchant, plan,
                new SubscriptionView.Price(monthly, currency, "MONTHLY"),
                monthly == null ? null : new SubscriptionView.Amount(monthly, currency),
                null, null, state, 1, null, null, null);
    }

    private static SubscriptionView sub(String merchant, String monthly) {
        return sub(merchant, null, monthly, "MAD", "CONFIRMED_BILLING");
    }

    @Test
    void categoriesComeFromTheFixedListOnly() {
        assertThat(ServiceCategories.categoryOf("Spotify")).contains(ServiceCategories.MUSIC_STREAMING);
        assertThat(ServiceCategories.categoryOf("Apple Music")).contains(ServiceCategories.MUSIC_STREAMING);
        assertThat(ServiceCategories.categoryOf("Disney+")).contains(ServiceCategories.VIDEO_STREAMING);
        assertThat(ServiceCategories.categoryOf("Spotify Premium Duo")).contains(ServiceCategories.MUSIC_STREAMING);
        assertThat(ServiceCategories.categoryOf("Google One")).contains(ServiceCategories.CLOUD_STORAGE);
        // Partly overlapping bundles and unknown services get no category, so Fortis says nothing about them.
        assertThat(ServiceCategories.categoryOf("YouTube Premium")).isEmpty();
        assertThat(ServiceCategories.categoryOf("Amazon Prime")).isEmpty();
        assertThat(ServiceCategories.categoryOf("Canva")).isEmpty();
        assertThat(ServiceCategories.categoryOf("Apple")).isEmpty(); // "apple" alone is not Apple Music
        assertThat(ServiceCategories.categoryOf("")).isEmpty();
        assertThat(ServiceCategories.categoryOf(null)).isEmpty();
    }

    @Test
    void twoMusicServicesDoTheSameJobAndTheirCostIsAddedExactly() {
        List<Overlaps.Overlap> found = Overlaps.find(List.of(
                sub("Spotify", "59.99"), sub("Deezer", "64.99"), sub("Netflix", "65.00"), sub("Canva", "110.00")));

        assertThat(found).singleElement().satisfies(o -> {
            assertThat(o.kind()).isEqualTo(Overlaps.SAME_JOB);
            assertThat(o.category()).isEqualTo(ServiceCategories.MUSIC_STREAMING);
            assertThat(o.members()).extracting(Overlaps.Member::merchant).containsExactlyInAnyOrder("Spotify", "Deezer");
            assertThat(o.monthlyTotals()).containsExactly(Map.of("currency", "MAD", "monthly", "124.98"));
            assertThat(o.totalComplete()).isTrue();
            assertThat(Overlaps.title(o)).isEqualTo("Possible overlap");
            assertThat(Overlaps.body(o)).isIn(
                    "Deezer and Spotify both do music streaming. Together: 124.98 MAD a month. Open Fortis to review them.",
                    "Spotify and Deezer both do music streaming. Together: 124.98 MAD a month. Open Fortis to review them.");
        });
    }

    @Test
    void twoPlansOfOneServiceAreAPossibleDuplicatePlan() {
        List<Overlaps.Overlap> found = Overlaps.find(List.of(
                sub("Netflix", "Standard", "65.00", "MAD", "CONFIRMED_BILLING"),
                sub("netflix", "Basic", "45.00", "MAD", "LIKELY")));

        assertThat(found).singleElement().satisfies(o -> {
            assertThat(o.kind()).isEqualTo(Overlaps.SAME_SERVICE);
            assertThat(Overlaps.title(o)).isEqualTo("Possible duplicate plan");
            assertThat(Overlaps.body(o)).startsWith("You may have 2 Netflix subscriptions. Together: 110.00 MAD a month.");
        });
    }

    @Test
    void severalSpellingsOfOneServiceAlwaysGiveTheSameName() {
        // Members are ordered partly by their random id: the name must not depend on that order.
        assertThat(Overlaps.displayName(List.of("netflix", "Netflix"))).isEqualTo("Netflix");
        assertThat(Overlaps.displayName(List.of("Netflix", "netflix"))).isEqualTo("Netflix");
        assertThat(Overlaps.displayName(List.of("NETFLIX", "Netflix"))).isEqualTo("NETFLIX");
    }

    @Test
    void endedSubscriptionsNeverCount() {
        assertThat(Overlaps.find(List.of(
                sub("Spotify", null, "59.99", "MAD", "CANCELLED_CONFIRMED"),
                sub("Deezer", "64.99")))).isEmpty();
        assertThat(Overlaps.find(List.of(
                sub("Spotify", null, "59.99", "MAD", "EXPIRED"),
                sub("Spotify", "59.99")))).isEmpty();
    }

    @Test
    void currenciesAreNeverMixedAndAnUnknownAmountMakesTheTotalAMinimum() {
        Overlaps.Overlap o = Overlaps.find(List.of(
                sub("Spotify", null, "9.99", "EUR", "CONFIRMED_BILLING"),
                sub("Deezer", "64.99"),
                sub("Anghami", null, null, null, "CONFIRMED_BILLING"))).get(0);

        assertThat(o.monthlyTotals()).containsExactly(
                Map.of("currency", "EUR", "monthly", "9.99"), Map.of("currency", "MAD", "monthly", "64.99"));
        assertThat(o.totalComplete()).isFalse();
        assertThat(Overlaps.body(o)).contains(" all do music streaming. Together: at least 9.99 EUR + 64.99 MAD a month.");
    }

    @Test
    void theGroupKeyIsStableWhateverTheOrderAndChangesWithAnewMember() {
        SubscriptionView spotify = sub("Spotify", "59.99");
        SubscriptionView deezer = sub("Deezer", "64.99");
        String key = Overlaps.find(List.of(spotify, deezer)).get(0).key();

        assertThat(Overlaps.find(List.of(deezer, spotify)).get(0).key()).isEqualTo(key);
        assertThat(Overlaps.find(List.of(deezer, spotify, sub("Tidal", "50.00"))).get(0).key()).isNotEqualTo(key);
    }

    @Test
    void sameServiceAndSameJobCanBothBeFound() {
        List<Overlaps.Overlap> found = Overlaps.find(List.of(
                sub("Spotify", "59.99"), sub("Spotify", "29.99"), sub("Deezer", "64.99")));

        assertThat(found).extracting(Overlaps.Overlap::kind).containsExactly(Overlaps.SAME_SERVICE, Overlaps.SAME_JOB);
        assertThat(found.get(1).members()).hasSize(3);
    }

    @Test
    void oneServiceAloneIsNoOverlap() {
        assertThat(Overlaps.find(List.of(sub("Spotify", "59.99"), sub("Netflix", "65.00"), sub("iCloud+", "9.99"))))
                .isEmpty();
    }
}
