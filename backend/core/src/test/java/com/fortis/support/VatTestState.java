package com.fortis.support;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The country's VAT check (research lookups of the reserved key "vat", ADR 0017) is shared by every test in the
 * database. A price check queues it when due, so tests that are not about VAT call {@link #answeredJustNow} to make
 * it not due, and the VAT tests call {@link #none} to start from nothing.
 */
public final class VatTestState {

    private VatTestState() {
    }

    /** No VAT check at all. */
    public static void none(JdbcClient jdbc) {
        jdbc.sql("DELETE FROM research_lookups WHERE provider = 'vat'").update(); // findings cascade
    }

    /** A VAT check answered just now (country not supported): no new one is due for 30 days. */
    public static void answeredJustNow(JdbcClient jdbc) {
        none(jdbc);
        jdbc.sql("""
                        INSERT INTO research_lookups (provider, provider_name, country, status, requested_at, completed_at)
                        VALUES ('vat', 'VAT', 'MA', 'NOT_SUPPORTED', now(), now())""").update();
    }
}
