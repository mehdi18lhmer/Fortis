package com.fortis.explore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Explore (ARCHITECTURE.md §11.1, §15 screen 6): the curated services Fortis supports, with their
 * region, verification date and source always visible.
 *
 * Only facts are shown: no ranking by a model, no "you should switch". A price appears only when it
 * is verified, official, for the requested country and not expired (§3.2, §19, §20).
 */
@Service
public class ExploreService {

    private final ExploreRepository catalog;
    private final Clock clock;
    private final Duration staleAfter;

    public ExploreService(ExploreRepository catalog, Clock clock,
            @Value("${fortis.catalog.stale-after:P90D}") Duration staleAfter) {
        this.catalog = catalog;
        this.clock = clock;
        this.staleAfter = staleAfter;
    }

    @Transactional(readOnly = true)
    public ExplorePage explore(UUID userId, ExploreQuery query) {
        String country = ExploreQuery.blankToNull(query.country());
        String lang = query.lang() != null ? query.lang() : languageOf(userId);
        int page = query.pageOrDefault();
        int size = query.sizeOrDefault();
        Instant now = clock.instant();

        List<ExploreRepository.Entry> rows = catalog.find(userId, ExploreQuery.blankToNull(query.category()), country,
                ExploreQuery.blankToNull(query.q()), lang, size + 1, page * size);
        boolean hasMore = rows.size() > size;
        List<ExploreRepository.Entry> entries = hasMore ? rows.subList(0, size) : rows;

        Map<UUID, List<ExploreServiceView.PlanPrice>> prices = country == null
                ? Map.of()
                : catalog.currentPrices(entries.stream().map(ExploreRepository.Entry::id).toList(), country, now);
        Instant staleBefore = now.minus(staleAfter);

        List<ExploreServiceView> items = entries.stream()
                .map(e -> new ExploreServiceView(e.id(), e.name(), e.category(), e.regions(), e.description(),
                        e.availability(), e.verifiedAt(), e.verifiedAt().isBefore(staleBefore), e.source(),
                        e.matchesInterests(), prices.getOrDefault(e.id(), List.of())))
                .toList();
        return new ExplorePage(items, page, size, hasMore, country);
    }

    private String languageOf(UUID userId) {
        String lang = catalog.userLanguage(userId);
        return lang != null && List.of("en", "fr", "ar").contains(lang) ? lang : "en";
    }
}
