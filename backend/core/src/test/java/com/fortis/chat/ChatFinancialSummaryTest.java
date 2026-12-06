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
        assertThat(totals).containsExactly(
                Map.of("currency", "EUR", "monthly", "9.99", "yearly", "119.88", "subscriptions", 1),
                Map.of("currency", "MAD", "monthly", "268.99", "yearly", "3227.88", "subscriptions", 3));
        assertThat(summary.get("notCounted")).isEqualTo(List.of("Synthetic Unknown"));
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
}
