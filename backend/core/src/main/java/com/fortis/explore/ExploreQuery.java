package com.fortis.explore;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * The query string of GET /v1/explore/services. Every filter is optional.
 *
 * @param category exact category, case ignored (e.g. "Productivity")
 * @param country  ISO 3166-1 alpha-2 (e.g. "MA"): only services offered there, WITH their verified prices there.
 *                 Without a country no price is shown: a price is only meaningful for one region (§3.2).
 * @param q        part of the service name or one of its aliases, case ignored
 * @param lang     language of the description: en, fr or ar. Default: the user's locale, then English.
 * @param page     0-based page number
 * @param size     entries per page, 1 to 50 (default 20)
 */
public record ExploreQuery(
        @Size(max = 50, message = "category must be at most 50 characters") String category,
        @Pattern(regexp = "^[A-Z]{2}$", message = "country must be an ISO country code like MA") String country,
        @Size(max = 100, message = "q must be at most 100 characters") String q,
        @Pattern(regexp = "^(en|fr|ar)$", message = "lang must be en, fr or ar") String lang,
        @Min(value = 0, message = "page must be 0 or more") @Max(value = 1000, message = "page must be at most 1000")
        Integer page,
        @Min(value = 1, message = "size must be 1 to 50") @Max(value = 50, message = "size must be 1 to 50")
        Integer size) {

    static final int DEFAULT_SIZE = 20;

    int pageOrDefault() {
        return page == null ? 0 : page;
    }

    int sizeOrDefault() {
        return size == null ? DEFAULT_SIZE : size;
    }

    /** Blank filters count as "no filter". */
    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
