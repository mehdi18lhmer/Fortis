package com.fortis.explore;

import java.util.List;

/**
 * The answer of GET /v1/explore/services.
 *
 * @param pricingCountry the country the prices are for; null when no country was given (then no prices)
 * @param hasMore        true if page + 1 has entries
 */
public record ExplorePage(List<ExploreServiceView> items, int page, int size, boolean hasMore, String pricingCountry) {
}
