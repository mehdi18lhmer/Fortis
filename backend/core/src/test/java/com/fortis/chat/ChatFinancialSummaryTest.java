package com.fortis.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.fortis.subscriptions.SubscriptionView;

/** get_financial_summary: exact, per-currency totals (no database needed). All data is synthetic. */
class ChatFinancialSummaryTest {

    private static SubscriptionView sub(String merchant, String monthly, String currency, String state) {
        return new SubscriptionView(UUID.randomUUID(), merchant, null, null,
                monthly == null ? null : new SubscriptionView.Amount(monthly, currency),
                null, null, state, 1, null, null, "NONE_CONNECTED");
    }

    @Test
    @SuppressWarnings("unchecked")
    void addsExactlyPerCurrencyAndListsWhatItCouldNotCount() {
        Map<String, Object> summary = ChatTools.financialSummary(List.of(
                sub("Synthetic Spotify", "59.9900", "MAD", "LIKELY"),
                sub("Synthetic Netflix", "99.0000", "MAD", "LIKELY"),
                sub("Synthetic Canva", "110.0000", "MAD", "CONFIRMED_BILLING"),
                sub("Synthetic Notion", "9.99", "EUR", "LIKELY"),
                sub("Synthetic Unknown", null, null, "LIKELY"),
                sub("Synthetic Old", "500.00", "MAD", "CANCELLED_CONFIRMED")));

        assertThat(summary.get("activeSubscriptions")).isEqualTo(5);
        List<Map<String, Object>> totals = (List<Map<String, Object>>) summary.get("totalsByCurrency");
        assertThat(totals).extracting(t -> t.get("currency"), t -> t.get("monthly"), t -> t.get("yearly"), t -> t.get("subscriptions"))
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("EUR", "9.99", "119.88", 1),
                        org.assertj.core.groups.Tuple.tuple("MAD", "268.99", "3227.88", 3));
        assertThat(summary.get("notCounted")).isEqualTo(List.of("Synthetic Unknown"));
    }

    private static SubscriptionView priced(String merchant, String price, String cycle, String monthly) {
        return new SubscriptionView(UUID.randomUUID(), merchant, merchant + " plan",
                new SubscriptionView.Price(price, "MAD", cycle), new SubscriptionView.Amount(monthly, "MAD"),
                null, null, "LIKELY", 1, null, null, "NONE_CONNECTED");
    }

    /** Seen live (2026-12-07): the model called a 1299.00 MAD yearly plan "the most expensive" over a 110.00 MAD monthly one. */
    @Test
    @SuppressWarnings("unchecked")
    void ranksByMonthlyCostSoAYearlyPriceIsNotTheMostExpensive() {
        Map<String, Object> summary = ChatTools.financialSummary(List.of(
                priced("Synthetic Spotify", "59.99", "MONTHLY", "59.99"),
                priced("Synthetic Disney", "1299.00", "YEARLY", "108.25"),
                priced("Synthetic Canva", "110.00", "MONTHLY", "110.00"),
                priced("Synthetic Netflix", "65.00", "MONTHLY", "65.00")));

        Map<String, Object> mad = ((List<Map<String, Object>>) summary.get("totalsByCurrency")).getFirst();
        List<Map<String, Object>> ranked = (List<Map<String, Object>>) mad.get("byMonthlyCost");
        assertThat(ranked).extracting(r -> r.get("merchant"), r -> r.get("monthly")).containsExactly(
                org.assertj.core.groups.Tuple.tuple("Synthetic Canva", "110.00"),
                org.assertj.core.groups.Tuple.tuple("Synthetic Disney", "108.25"),
                org.assertj.core.groups.Tuple.tuple("Synthetic Netflix", "65.00"),
                org.assertj.core.groups.Tuple.tuple("Synthetic Spotify", "59.99"));
        assertThat((Map<String, Object>) ranked.get(1).get("price")).containsEntry("billingCycle", "YEARLY");
        assertThat((String) summary.get("note")).contains("first is the most expensive per month");
    }

    @Test
    void ordersSubscriptionsByMonthlyCostWithUnknownAmountsLast() {
        List<SubscriptionView> ordered = ChatTools.byMonthlyCost(List.of(
                sub("Synthetic Unknown", null, null, "LIKELY"),
                sub("Synthetic Small", "9.5", "MAD", "LIKELY"),
                sub("Synthetic Big", "100", "MAD", "LIKELY"),
                sub("Synthetic Euro", "12.00", "EUR", "LIKELY"),
                sub("Synthetic Mid", "65.00", "MAD", "LIKELY")));
        // Amounts are compared as numbers (100 > 65.00 > 9.5), within each currency; never across currencies.
        assertThat(ordered).extracting(SubscriptionView::merchant).containsExactly(
                "Synthetic Euro", "Synthetic Big", "Synthetic Mid", "Synthetic Small", "Synthetic Unknown");
    }

    @Test
    void anEmptyAccountHasNoTotals() {
        Map<String, Object> summary = ChatTools.financialSummary(List.of());
        assertThat(summary.get("activeSubscriptions")).isEqualTo(0);
        assertThat((List<?>) summary.get("totalsByCurrency")).isEmpty();
    }

    @Test
    void theToolIsOnTheAllowlist() {
        assertThat(ChatTools.NAMES).contains(ChatTools.GET_FINANCIAL_SUMMARY);
    }

    @org.junit.jupiter.api.Test
    void thePriceNoteNeverOffersACheckThatJustFoundNothing() {
        assertThat(ChatTools.noteFor("NOT_CHECKED", true)).contains("button under your answer");
        assertThat(ChatTools.noteFor("EXPIRED", true)).contains("button under your answer");
        assertThat(ChatTools.noteFor("DONE", true)).contains("could not verify any price").contains("do NOT offer another check");
        assertThat(ChatTools.noteFor("DONE", false)).contains("source site and the check date").doesNotContain("button");
        assertThat(ChatTools.noteFor("CHECKING", true)).contains("checking").doesNotContain("button under");
    }
    @Test
    void listsSubscriptionsThatMayDoTheSameJobWithTheirCostTogether() {
        Map<String, Object> summary = ChatTools.financialSummary(List.of(
                sub("Spotify", "59.99", "MAD", "CONFIRMED_BILLING"),
                sub("Apple Music", "49.00", "MAD", "CONFIRMED_BILLING"),
                sub("Canva", "110.00", "MAD", "CONFIRMED_BILLING")));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> overlaps = (List<Map<String, Object>>) summary.get("overlaps");
        assertThat(overlaps).singleElement().satisfies(o -> {
            assertThat(o).containsEntry("kind", "SAME_JOB").containsEntry("job", "music streaming")
                    .containsEntry("togetherIsComplete", true)
                    .containsEntry("monthlyTogether", List.of(Map.of("currency", "MAD", "monthly", "108.99")));
            assertThat(o.toString()).doesNotContain("Canva");
        });
        assertThat((String) summary.get("overlapNote")).contains("may do the same job").contains("only the user knows");
    }
}

