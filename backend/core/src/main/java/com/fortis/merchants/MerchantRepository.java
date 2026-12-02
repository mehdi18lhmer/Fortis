package com.fortis.merchants;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * STEP 4 — The canonical merchant list (table merchants; ARCHITECTURE.md §5 "merchants/").
 *
 * "Canva", "canva" and "CANVA" must become ONE merchant, otherwise one user could end up with three
 * Canva subscriptions. This first version normalizes simply: trim, collapse spaces, and compare
 * case-insensitively against the name AND the known aliases.
 *
 * KNOWN LIMITATION (first slice): an unknown merchant is created from the name the user confirmed.
 * The merchants table is shared by all users, so later it should only hold curated names; user-typed
 * names would go to a per-user place until reviewed. Fine for the vertical slice, noted for later.
 */
@Repository
public class MerchantRepository {

    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final JdbcClient jdbc;

    public MerchantRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** "  canva   Pro " -> "canva Pro" (case is kept for display; matching ignores it). */
    public static String clean(String name) {
        return SPACES.matcher(name.strip()).replaceAll(" ");
    }

    /** The merchant with this name or alias (case-insensitive), creating it if none exists. */
    public UUID findOrCreate(String name) {
        String cleaned = clean(name);
        return find(cleaned).orElseGet(() -> {
            // ON CONFLICT DO NOTHING: if another request created it a millisecond ago, we insert
            // nothing and simply read theirs below.
            jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:name) ON CONFLICT (normalized_name) DO NOTHING")
                    .param("name", cleaned)
                    .update();
            return find(cleaned).orElseThrow();
        });
    }

    private Optional<UUID> find(String cleaned) {
        return jdbc.sql("""
                        SELECT id FROM merchants
                         WHERE lower(normalized_name) = lower(:name)
                            OR EXISTS (SELECT 1 FROM jsonb_array_elements_text(aliases) AS alias
                                        WHERE lower(alias) = lower(:name))
                         ORDER BY created_at, id
                         LIMIT 1
                        """)
                .param("name", cleaned)
                .query(UUID.class)
                .optional();
    }
}
