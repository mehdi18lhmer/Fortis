package com.fortis.research;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Plan matching and price comparison, with synthetic prices. */
class PriceComparisonTest {

    private static PriceCheckView.OfficialPrice price(String plan, String amount, String cycle) {
        return new PriceCheckView.OfficialPrice(plan, amount, "MAD", cycle, "UNKNOWN", "https://www.spotify.com/ma-fr/premium/",
                "www.spotify.com", Instant.parse("2026-12-04T10:00:00Z"), false);
    }

    private static final List<PriceCheckView.OfficialPrice> SPOTIFY = List.of(
            price("Premium Personnel", "45", "MONTHLY"), price("Premium Duo", "60", "MONTHLY"),
            price("Premium Famille", "75", "MONTHLY"), price("Premium Étudiants", "23", "MONTHLY"));

    @Test
    void plansMatchAcrossLanguagesAccentsAndTheProviderName() {
        assertThat(PriceComparison.matchPlan("Premium Individual", "MAD", "MONTHLY", SPOTIFY, "spotify")).isZero();
        assertThat(PriceComparison.matchPlan("Spotify Premium Family", "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(2);
        assertThat(PriceComparison.matchPlan("premium etudiant", "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(3);
        assertThat(PriceComparison.matchPlan("Duo", "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(1);
    }

    @Test
    void anAmbiguousOrUnknownPlanMatchesNothing() {
        assertThat(PriceComparison.matchPlan("Premium", "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(-1);
        assertThat(PriceComparison.matchPlan(null, "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(-1);
        assertThat(PriceComparison.matchPlan("Gold", "MAD", "MONTHLY", SPOTIFY, "spotify")).isEqualTo(-1);
    }

    @Test
    void theSamePlanListedMonthlyAndYearlyPicksTheUsersCycle() {
        var prices = List.of(price("Standard", "800", "ANNUAL"), price("Standard", "80", "MONTHLY"));
        assertThat(PriceComparison.matchPlan("Standard", "MAD", "MONTHLY", prices, "netflix")).isEqualTo(1);
        assertThat(PriceComparison.matchPlan("Standard", "MAD", "ANNUAL", prices, "netflix")).isZero();
    }

    @Test
    void comparesOnlyLikeForLike() {
        var more = PriceComparison.compare("Premium Individual", new BigDecimal("49.99"), "MAD", "MONTHLY", SPOTIFY, 0);
        assertThat(more.result()).isEqualTo("YOU_PAY_MORE");
        assertThat(more.difference()).isEqualTo("4.99");
        assertThat(more.officialAmount()).isEqualTo("45");

        assertThat(PriceComparison.compare("Premium Individual", new BigDecimal("45.0000"), "MAD", "MONTHLY", SPOTIFY, 0).result())
                .isEqualTo("SAME");
        var less = PriceComparison.compare("Duo", new BigDecimal("50"), "MAD", "MONTHLY", SPOTIFY, 1);
        assertThat(less.result()).isEqualTo("YOU_PAY_LESS");
        assertThat(less.difference()).isEqualTo("10");

        assertThat(PriceComparison.compare("Duo", new BigDecimal("6"), "EUR", "MONTHLY", SPOTIFY, 1).result()).isEqualTo("NOT_COMPARABLE");
        assertThat(PriceComparison.compare("Duo", new BigDecimal("600"), "MAD", "ANNUAL", SPOTIFY, 1).result()).isEqualTo("NOT_COMPARABLE");
        assertThat(PriceComparison.compare("Duo", null, null, null, SPOTIFY, 1).result()).isEqualTo("YOUR_PRICE_UNKNOWN");
        assertThat(PriceComparison.compare("Gold", new BigDecimal("6"), "MAD", "MONTHLY", SPOTIFY, -1).result()).isEqualTo("NO_MATCHING_PLAN");
        assertThat(PriceComparison.compare("Gold", new BigDecimal("6"), "MAD", "MONTHLY", List.of(), -1)).isNull();
    }

    @Test
    void providerKeysMatchTheAiService() {
        assertThat(ResearchService.providerKey("Disney+")).isEqualTo("disney");
        assertThat(ResearchService.providerKey("YouTube Premium")).isEqualTo("youtubepremium");
        assertThat(ResearchService.providerKey("Déezer")).isEqualTo("deezer");
        assertThat(ResearchService.providerKey("نتفليكس")).isEmpty();
    }
}
