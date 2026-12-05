package com.fortis.explore;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the curated catalog (service_catalog, merchants, research_findings: V1, V5). Read-only.
 * The catalog is public data; only the interest match reads this user's own preferences.
 */
@Repository
public class ExploreRepository {

    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ExploreRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** One catalog row before prices are attached. */
    record Entry(UUID id, String name, String category, List<String> regions, String description,
            String availability, Instant verifiedAt, String source, boolean matchesInterests) {
    }

    /** The user's language from users.locale ("fr-MA" -> "fr"); null if unknown. */
    public String userLanguage(UUID userId) {
        return jdbc.sql("SELECT lower(left(locale, 2)) FROM users WHERE id = :userId")
                .param("userId", userId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /**
     * One page of entries, plus one extra row to know if there is a next page.
     * Only fixed SQL fragments are added for the filters; every value is a bound parameter.
     * Order: the user's interests first, then by name, then id (stable across pages).
     */
    public List<Entry> find(UUID userId, String category, String country, String q, String lang, int limit,
            int offset) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id, m.normalized_name AS name, c.category, c.supported_regions::text AS regions,
                       COALESCE(c.descriptions ->> :lang, c.descriptions ->> 'en',
                                (SELECT d.value FROM jsonb_each_text(c.descriptions) d ORDER BY d.key LIMIT 1))
                           AS description,
                       c.availability_status, c.verified_at, c.source,
                       EXISTS (SELECT 1
                                 FROM user_preferences p,
                                      jsonb_array_elements_text(p.declared_interests) AS i(interest)
                                WHERE p.user_id = :userId AND lower(i.interest) = lower(c.category)) AS matches
                  FROM service_catalog c
                  JOIN merchants m ON m.id = c.merchant_id
                 WHERE c.availability_status <> 'UNAVAILABLE'
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("userId", userId);
        params.put("lang", lang);
        if (category != null) {
            sql.append("   AND lower(c.category) = lower(:category)\n");
            params.put("category", category);
        }
        if (country != null) {
            sql.append("   AND c.supported_regions @> jsonb_build_array(CAST(:country AS text))\n");
            params.put("country", country);
        }
        if (q != null) {
            sql.append("""
                       AND (m.normalized_name ILIKE :pattern ESCAPE '\\'
                            OR EXISTS (SELECT 1 FROM jsonb_array_elements_text(m.aliases) AS a(alias)
                                        WHERE a.alias ILIKE :pattern ESCAPE '\\'))
                    """);
            params.put("pattern", "%" + likeEscape(q) + "%");
        }
        sql.append("""
                 ORDER BY matches DESC, lower(m.normalized_name), c.id
                 LIMIT :limit OFFSET :offset
                """);
        params.put("limit", limit);
        params.put("offset", offset);

        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, n) -> new Entry(
                        rs.getObject("id", UUID.class),
                        rs.getString("name"),
                        rs.getString("category"),
                        json.readValue(rs.getString("regions"), STRINGS),
                        rs.getString("description"),
                        rs.getString("availability_status"),
                        rs.getObject("verified_at", OffsetDateTime.class).toInstant(),
                        rs.getString("source"),
                        rs.getBoolean("matches")))
                .list();
    }

    /**
     * Current prices in one country for these services: VERIFIED, from the provider's OFFICIAL site,
     * a plan price, and not expired at `now`. Cheapest first.
     */
    public Map<UUID, List<ExploreServiceView.PlanPrice>> currentPrices(Collection<UUID> serviceIds, String country,
            Instant now) {
        Map<UUID, List<ExploreServiceView.PlanPrice>> byService = new LinkedHashMap<>();
        if (serviceIds.isEmpty()) {
            return byService;
        }
        jdbc.sql("""
                        SELECT service_id, plan, claimed_amount, currency, billing_cycle, tax_treatment,
                               source_url, retrieved_at, verified_at, expires_at
                          FROM research_findings
                         WHERE service_id IN (:ids)
                           AND country = :country
                           AND status = 'VERIFIED'
                           AND claim_type = 'PLAN_PRICE'
                           AND source_kind = 'OFFICIAL_PROVIDER'
                           AND expires_at > :now
                         ORDER BY service_id, claimed_amount, plan NULLS LAST, id
                        """)
                .param("ids", serviceIds)
                .param("country", country)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query(rs -> {
                    byService.computeIfAbsent(rs.getObject("service_id", UUID.class), k -> new ArrayList<>())
                            .add(new ExploreServiceView.PlanPrice(
                                    rs.getString("plan"),
                                    rs.getBigDecimal("claimed_amount").stripTrailingZeros().toPlainString(),
                                    rs.getString("currency"),
                                    rs.getString("billing_cycle"),
                                    rs.getString("tax_treatment"),
                                    rs.getString("source_url"),
                                    rs.getObject("retrieved_at", OffsetDateTime.class).toInstant(),
                                    rs.getObject("verified_at", OffsetDateTime.class).toInstant(),
                                    rs.getObject("expires_at", OffsetDateTime.class).toInstant()));
                });
        return byService;
    }

    /** "50%_off" -> "50\%\_off": the user's text is matched literally, never as a LIKE pattern. */
    static String likeEscape(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
