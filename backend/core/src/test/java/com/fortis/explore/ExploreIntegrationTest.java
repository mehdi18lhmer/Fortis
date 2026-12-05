package com.fortis.explore;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * GET /v1/explore/services on real PostgreSQL (ARCHITECTURE.md §11.1, §15 screen 6, §19, §20).
 * Every test uses its own random category, so rows from other tests never interfere.
 *
 * Run only this class: ./mvnw test -Dtest=ExploreIntegrationTest
 */
@IntegrationTest
class ExploreIntegrationTest {

    private static final String URL = "/v1/explore/services";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private UUID user;
    private String category;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        category = "Cat-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ---- fixtures ----

    private static OffsetDateTime ago(Duration d) {
        return Instant.now().minus(d).atOffset(ZoneOffset.UTC);
    }

    private UUID merchant(String name, String aliasesJson) {
        return jdbc.sql("INSERT INTO merchants (normalized_name, aliases) VALUES (:n, CAST(:a AS jsonb)) RETURNING id")
                .param("n", name + " " + UUID.randomUUID().toString().substring(0, 6)).param("a", aliasesJson)
                .query(UUID.class).single();
    }

    private UUID service(UUID merchantId, String regionsJson, String descriptionsJson, String availability,
            OffsetDateTime verifiedAt) {
        return jdbc.sql("""
                        INSERT INTO service_catalog (merchant_id, category, supported_regions, descriptions, source,
                                                     verified_at, availability_status)
                        VALUES (:m, :c, CAST(:r AS jsonb), CAST(:d AS jsonb), 'manual-review', :v, :a) RETURNING id""")
                .param("m", merchantId).param("c", category).param("r", regionsJson).param("d", descriptionsJson)
                .param("v", verifiedAt).param("a", availability).query(UUID.class).single();
    }

    private UUID service(String name) {
        return service(merchant(name, "[]"), "[\"MA\"]", "{\"en\": \"" + name + " in English\"}", "AVAILABLE",
                ago(Duration.ofDays(1)));
    }

    private void price(UUID serviceId, String plan, String amount, String country, String status, String sourceKind,
            String claimType, OffsetDateTime expiresAt) {
        jdbc.sql("""
                        INSERT INTO research_findings (service_id, provider, plan, country, claim_type, claimed_amount,
                                currency, billing_cycle, tax_treatment, source_url, source_domain, source_kind,
                                retrieved_at, verified_at, expires_at, status)
                        VALUES (:s, 'synthetic', :p, :country, :type, CAST(:amount AS numeric), 'MAD', 'MONTHLY',
                                'INCLUDED', 'https://synthetic.example/pricing', 'synthetic.example', :kind,
                                :retrieved, :verified, :expires, :status)""")
                .param("s", serviceId).param("p", plan).param("country", country).param("type", claimType)
                .param("amount", amount).param("kind", sourceKind).param("retrieved", ago(Duration.ofDays(40)))
                .param("verified", "VERIFIED".equals(status) ? ago(Duration.ofDays(39)) : null)
                .param("expires", expiresAt).param("status", status).update();
    }

    private ResultActions explore(String query) throws Exception {
        return mvc.perform(get(URL + "?category=" + category + query).with(TestUsers.as(user)));
    }

    private ResultActions search(String q) throws Exception {
        return mvc.perform(get(URL).param("category", category).param("q", q).with(TestUsers.as(user)));
    }

    // ---- tests ----

    @Test
    void listsAvailableServicesWithRegionVerificationDateAndSource() throws Exception {
        UUID shown = service(merchant("Synthetic Notes", "[]"), "[\"MA\", \"FR\"]", "{\"en\": \"Notes app\"}",
                "LIMITED", ago(Duration.ofDays(3)));
        service(merchant("Synthetic Gone", "[]"), "[\"MA\"]", "{}", "UNAVAILABLE", ago(Duration.ofDays(3)));
        jdbc.sql("""
                        INSERT INTO service_catalog (category, source, verified_at, availability_status)
                        VALUES (:c, 'manual-review', now(), 'AVAILABLE')""").param("c", category).update(); // no merchant

        explore("")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(shown.toString()))
                .andExpect(jsonPath("$.items[0].category").value(category))
                .andExpect(jsonPath("$.items[0].regions", contains("MA", "FR")))
                .andExpect(jsonPath("$.items[0].description").value("Notes app"))
                .andExpect(jsonPath("$.items[0].availability").value("LIMITED"))
                .andExpect(jsonPath("$.items[0].catalogVerifiedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].catalogSource").value("manual-review"))
                .andExpect(jsonPath("$.items[0].stale").value(false))
                .andExpect(jsonPath("$.items[0].prices", hasSize(0)))
                .andExpect(jsonPath("$.pricingCountry").value(nullValue()))
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void aCountryShowsOnlyServicesOfferedThereWithOnlyCurrentVerifiedOfficialPrices() throws Exception {
        UUID ma = service("Synthetic Cloud");
        service(merchant("Synthetic FR only", "[]"), "[\"FR\"]", "{}", "AVAILABLE", ago(Duration.ofDays(1)));
        OffsetDateTime future = ago(Duration.ofDays(-30));
        price(ma, "pro", "99.00", "MA", "VERIFIED", "OFFICIAL_PROVIDER", "PLAN_PRICE", future);
        price(ma, "basic", "39.9900", "MA", "VERIFIED", "OFFICIAL_PROVIDER", "PLAN_PRICE", future);
        // Never shown as current:
        price(ma, "old", "10", "MA", "VERIFIED", "OFFICIAL_PROVIDER", "PLAN_PRICE", ago(Duration.ofDays(1))); // expired
        price(ma, "unchecked", "11", "MA", "PENDING_VERIFICATION", "OFFICIAL_PROVIDER", "PLAN_PRICE", future);
        price(ma, "rejected", "12", "MA", "REJECTED", "OFFICIAL_PROVIDER", "PLAN_PRICE", future);
        price(ma, "blog", "13", "MA", "VERIFIED", "OTHER", "PLAN_PRICE", future); // not the provider's site
        price(ma, "france", "14", "FR", "VERIFIED", "OFFICIAL_PROVIDER", "PLAN_PRICE", future); // other country

        explore("&country=MA")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pricingCountry").value("MA"))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(ma.toString()))
                .andExpect(jsonPath("$.items[0].prices[*].plan", contains("basic", "pro"))) // cheapest first
                .andExpect(jsonPath("$.items[0].prices[0].amount").value("39.99"))
                .andExpect(jsonPath("$.items[0].prices[0].currency").value("MAD"))
                .andExpect(jsonPath("$.items[0].prices[0].billingCycle").value("MONTHLY"))
                .andExpect(jsonPath("$.items[0].prices[0].taxTreatment").value("INCLUDED"))
                .andExpect(jsonPath("$.items[0].prices[0].sourceUrl").value("https://synthetic.example/pricing"))
                .andExpect(jsonPath("$.items[0].prices[0].retrievedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].prices[0].verifiedAt").isNotEmpty())
                .andExpect(jsonPath("$.items[0].prices[0].expiresAt").isNotEmpty());

        // Without a country: the same service, but no price (a price only means something for one region).
        explore("").andExpect(jsonPath("$.items[?(@.id == '" + ma + "')].prices[*]", hasSize(0)));
    }

    @Test
    void searchMatchesTheNameOrAnAliasAndTreatsWildcardsAsText() throws Exception {
        UUID byName = service(merchant("Synthetic Canva", "[]"), "[\"MA\"]", "{}", "AVAILABLE", ago(Duration.ofDays(1)));
        UUID byAlias = service(merchant("Synthetic Design", "[\"canva-like\"]"), "[\"MA\"]", "{}", "AVAILABLE",
                ago(Duration.ofDays(1)));
        service("Synthetic Other");

        search("CANVA").andExpect(jsonPath("$.items[*].id",
                containsInAnyOrder(byName.toString(), byAlias.toString())));
        search("%").andExpect(jsonPath("$.items", hasSize(0))); // "%" is not "everything"
        search("_").andExpect(jsonPath("$.items", hasSize(0)));
        search("  ").andExpect(jsonPath("$.items", hasSize(3))); // blank = no filter
    }

    @Test
    void theDescriptionFollowsTheRequestedLanguageThenTheUsersLocaleThenEnglish() throws Exception {
        service(merchant("Synthetic Lang", "[]"), "[\"MA\"]", "{\"en\": \"Hello\", \"fr\": \"Bonjour\"}", "AVAILABLE",
                ago(Duration.ofDays(1)));

        explore("&lang=fr").andExpect(jsonPath("$.items[0].description").value("Bonjour"));
        explore("&lang=ar").andExpect(jsonPath("$.items[0].description").value("Hello")); // no Arabic: English
        jdbc.sql("UPDATE users SET locale = 'fr-MA' WHERE id = :u").param("u", user).update();
        explore("").andExpect(jsonPath("$.items[0].description").value("Bonjour"));
    }

    @Test
    void anOldCatalogCheckIsMarkedStale() throws Exception {
        service(merchant("Synthetic Old", "[]"), "[\"MA\"]", "{}", "AVAILABLE", ago(Duration.ofDays(200)));
        explore("").andExpect(jsonPath("$.items[0].stale").value(true));
    }

    @Test
    void servicesMatchingTheUsersInterestsComeFirst() throws Exception {
        String other = category;
        UUID notMatching = service("Synthetic A");
        category = "Cat-" + UUID.randomUUID().toString().substring(0, 8);
        UUID matching = service("Synthetic Z");
        jdbc.sql("""
                        INSERT INTO user_preferences (user_id, declared_interests, preference_version)
                        VALUES (:u, jsonb_build_array(lower(:c)), 'test')""").param("u", user).param("c", category)
                .update();

        mvc.perform(get(URL + "?q=Synthetic&size=50").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.items[0].id").value(matching.toString()))
                .andExpect(jsonPath("$.items[0].matchesInterests").value(true))
                .andExpect(jsonPath("$.items[?(@.id == '" + notMatching + "')].matchesInterests", contains(false)));
        assertThat(other).isNotEqualTo(category);
    }

    @Test
    void pagesAreStableAndSayWhetherMoreExist() throws Exception {
        for (String name : new String[] {"Synthetic C", "Synthetic A", "Synthetic B"}) {
            service(name);
        }
        explore("&size=2&page=0").andExpect(jsonPath("$.items", hasSize(2))).andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items[0].name").value(org.hamcrest.Matchers.startsWith("Synthetic A")));
        explore("&size=2&page=1").andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items[0].name").value(org.hamcrest.Matchers.startsWith("Synthetic C")));
    }

    @Test
    void invalidFiltersAre400WithEveryBadOne() throws Exception {
        explore("&country=ma&lang=de&page=-1&size=500&q=" + "x".repeat(101))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/validation"))
                .andExpect(jsonPath("$.errors[*].field",
                        containsInAnyOrder("country", "lang", "page", "q", "size")));
        explore("&size=abc").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors[0].field").value("size"));
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }
}
