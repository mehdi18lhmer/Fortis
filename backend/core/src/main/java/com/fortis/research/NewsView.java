package com.fortis.research;

import java.time.Instant;
import java.util.List;

/**
 * Recent news about a subscription's provider (ADR 0018). Context only: never an official price and never a fact about
 * the user's bill.
 *
 * @param status         NOT_SUPPORTED (no name to search for), NOT_CHECKED, CHECKING, WAITING (queued until the model's
 *                       daily limit resets; it runs by itself), FAILED or DONE
 * @param checkedAt      when the latest answered check finished (null if none)
 * @param items          articles published in the last {@code fortis.news.max-age} days, newest first; kept from
 *                       earlier checks too, so a failed check never hides news already found
 * @param sourcesVersion the news-site allowlist the latest answer used (a draft until the team approves it)
 */
public record NewsView(String status, String provider, String country, Instant checkedAt, List<Item> items,
        String sourcesVersion) {

    /** @param official on the provider's own site (its newsroom or blog); else an allowlisted news site */
    public record Item(String title, String url, String sourceDomain, boolean official, String publishedOn, String topic,
            String quote) {
    }
}
