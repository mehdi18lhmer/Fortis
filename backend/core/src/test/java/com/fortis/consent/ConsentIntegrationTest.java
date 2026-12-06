package com.fortis.consent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

/**
 * POST / DELETE / GET /v1/consents on real PostgreSQL (ARCHITECTURE.md §6.1, §11.1, §13, §19.1).
 *
 * Run only this class: ./mvnw test -Dtest=ConsentIntegrationTest
 */
@IntegrationTest
class ConsentIntegrationTest {

    private static final String URL = "/v1/consents";
    private static final String POLICY = "consent-v1-draft"; // fortis.consent.policy-version

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private ConsentService service;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
    }

    private static String body(String source, String purpose, String scopeJson, String policyVersion) {
        return """
                {"sourceType": "%s", "purpose": "%s", "scope": %s, "policyVersion": "%s"}"""
                .formatted(source, purpose, scopeJson, policyVersion);
    }

    private ResultActions grant(UUID asUser, String json) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(asUser)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private String grantedId(String json) throws Exception {
        return JsonPath.read(grant(user, json).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private int activeRows(UUID owner) {
        return jdbc.sql("SELECT count(*) FROM consents WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", owner).query(Integer.class).single();
    }

    @Test
    void grantStoresTheConsentWithItsPolicyVersionScopeAndTime() throws Exception {
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{\"labels\": [\"receipts\"]}", POLICY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceType").value("EMAIL_RECEIPT"))
                .andExpect(jsonPath("$.purpose").value("DISCOVERY"))
                .andExpect(jsonPath("$.scope.labels[0]").value("receipts"))
                .andExpect(jsonPath("$.policyVersion").value(POLICY))
                .andExpect(jsonPath("$.grantedAt").isNotEmpty())
                .andExpect(jsonPath("$.revokedAt").value(nullValue()))
                .andExpect(jsonPath("$.active").value(true));

        Map<String, Object> row = jdbc.sql("""
                        SELECT source_type, purpose, policy_version, scope_json::text AS scope, revoked_at
                          FROM consents WHERE user_id = :u""")
                .param("u", user).query().singleRow();
        assertThat(row).containsEntry("source_type", "EMAIL_RECEIPT").containsEntry("purpose", "DISCOVERY")
                .containsEntry("policy_version", POLICY).containsEntry("revoked_at", null);
        assertThat((String) row.get("scope")).contains("receipts");
    }

    @Test
    void aMissingScopeIsStoredAsAnEmptyObject() throws Exception {
        grant(user, body("DOCUMENT_UPLOAD", "DISCOVERY", "null", POLICY)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.scope").isMap());
        assertThat(jdbc.sql("SELECT scope_json::text FROM consents WHERE user_id = :u").param("u", user)
                .query(String.class).single()).isEqualTo("{}");
    }

    @Test
    void grantingTheSameTermsAgainChangesNothing() throws Exception {
        String first = grantedId(body("EMAIL_RECEIPT", "DISCOVERY", "{\"a\": 1, \"b\": 2}", POLICY));

        // Same terms, keys in another order: still the same consent (compared as jsonb).
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{\"b\": 2, \"a\": 1}", POLICY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(first));

        assertThat(jdbc.sql("SELECT count(*) FROM consents WHERE user_id = :u").param("u", user)
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void newTermsCloseTheOldConsentAndKeepItsHistory() throws Exception {
        String first = grantedId(body("ANDROID_USAGE", "USAGE_MONITORING", "{\"apps\": [\"com.a\"]}", POLICY));

        String second = JsonPath.read(grant(user, body("ANDROID_USAGE", "USAGE_MONITORING",
                "{\"apps\": [\"com.a\", \"com.b\"]}", POLICY))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.id");

        assertThat(second).isNotEqualTo(first);
        assertThat(activeRows(user)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT revoked_at IS NOT NULL FROM consents WHERE id = CAST(:id AS uuid)")
                .param("id", first).query(Boolean.class).single()).isTrue();
    }

    @Test
    void emailProviderConsentsAreIndependent() throws Exception {
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{\"provider\":\"GMAIL\"}", POLICY))
                .andExpect(status().isCreated());
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{\"provider\":\"OUTLOOK\"}", POLICY))
                .andExpect(status().isCreated());

        assertThat(activeRows(user)).isEqualTo(2);
        assertThat(service.isActiveForProvider(user, "EMAIL_RECEIPT", "DISCOVERY", "GMAIL")).isTrue();
        assertThat(service.isActiveForProvider(user, "EMAIL_RECEIPT", "DISCOVERY", "OUTLOOK")).isTrue();

        grant(user, body("EMAIL_RECEIPT", "DISCOVERY",
                "{\"provider\":\"GMAIL\",\"folders\":[\"INBOX\"]}", POLICY)).andExpect(status().isCreated());
        assertThat(activeRows(user)).isEqualTo(2);
        assertThat(service.isActiveForProvider(user, "EMAIL_RECEIPT", "DISCOVERY", "GMAIL")).isTrue();
        assertThat(service.isActiveForProvider(user, "EMAIL_RECEIPT", "DISCOVERY", "OUTLOOK")).isTrue();
    }

    @Test
    void anOutdatedConsentTextIs409AndNothingIsStored() throws Exception {
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{}", "consent-v0"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/consent-policy-outdated"))
                .andExpect(jsonPath("$.currentPolicyVersion").value(POLICY));

        assertThat(activeRows(user)).isZero();
    }

    @Test
    void invalidRequestsAre400WithEveryBadField() throws Exception {
        grant(user, """
                {"sourceType": "BROWSER_HISTORY", "purpose": "TRAINING", "policyVersion": ""}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/validation"))
                .andExpect(jsonPath("$.errors[*].field").value(
                        org.hamcrest.Matchers.containsInAnyOrder("policyVersion", "purpose", "sourceType")));

        assertThat(activeRows(user)).isZero();
    }

    @Test
    void aTooLargeScopeIs400() throws Exception {
        String big = "{\"note\": \"" + "x".repeat(ConsentService.MAX_SCOPE_CHARS) + "\"}";
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", big, POLICY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("scope"));
        assertThat(activeRows(user)).isZero();
    }

    @Test
    void revokeKeepsTheRowAndRevokingAgainIsHarmless() throws Exception {
        String id = grantedId(body("EMAIL_RECEIPT", "DISCOVERY", "{}", POLICY));

        mvc.perform(delete(URL + "/" + id).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(delete(URL + "/" + id).with(TestUsers.as(user))).andExpect(status().isNoContent());

        mvc.perform(get(URL).with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.policyVersion").value(POLICY))
                .andExpect(jsonPath("$.consents", hasSize(1)))
                .andExpect(jsonPath("$.consents[0].id").value(id))
                .andExpect(jsonPath("$.consents[0].active").value(false))
                .andExpect(jsonPath("$.consents[0].revokedAt").isNotEmpty());

        // After a revoke, the user can allow it again: a NEW consent.
        grant(user, body("EMAIL_RECEIPT", "DISCOVERY", "{}", POLICY)).andExpect(status().isCreated());
        assertThat(activeRows(user)).isEqualTo(1);
    }

    @Test
    void aRevokeNeverFailsBecauseTheClocksDisagree() throws Exception {
        // granted_at written by PostgreSQL's clock, 5 s "ahead" of this server's clock.
        UUID id = jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, policy_version, granted_at)
                        VALUES (:u, 'EMAIL_RECEIPT', 'DISCOVERY', 'consent-v1-draft', now() + interval '5 seconds')
                        RETURNING id""")
                .param("u", user).query(UUID.class).single();

        mvc.perform(delete(URL + "/" + id).with(TestUsers.as(user))).andExpect(status().isNoContent());

        assertThat(jdbc.sql("SELECT revoked_at >= granted_at FROM consents WHERE id = :id").param("id", id)
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void anotherUsersConsentIsInvisibleAndCannotBeRevoked() throws Exception {
        UUID stranger = TestUsers.create(jdbc);
        String theirs = JsonPath.read(grant(stranger, body("EMAIL_RECEIPT", "DISCOVERY", "{}", POLICY))
                .andReturn().getResponse().getContentAsString(), "$.id");

        mvc.perform(delete(URL + "/" + theirs).with(TestUsers.as(user))).andExpect(status().isNotFound());
        mvc.perform(delete(URL + "/" + UUID.randomUUID()).with(TestUsers.as(user))).andExpect(status().isNotFound());
        mvc.perform(get(URL).with(TestUsers.as(user))).andExpect(jsonPath("$.consents", hasSize(0)));

        assertThat(activeRows(stranger)).isEqualTo(1); // still active
    }

    @Test
    void withoutLoginIs401() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON)
                .content(body("EMAIL_RECEIPT", "DISCOVERY", "{}", POLICY))).andExpect(status().isUnauthorized());
        mvc.perform(delete(URL + "/" + UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    @Test
    void twoGrantsAtTheSameMomentLeaveExactlyOneActiveConsent() throws Exception {
        ConsentRequest request = new ConsentRequest("EMAIL_RECEIPT", "DISCOVERY", Map.of("labels", List.of("x")), POLICY);
        CountDownLatch start = new CountDownLatch(1);
        Callable<ConsentService.Grant> task = () -> {
            start.await();
            return service.grant(user, request);
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ConsentService.Grant> a = pool.submit(task);
            Future<ConsentService.Grant> b = pool.submit(task);
            start.countDown();
            ConsentService.Grant first = a.get();
            ConsentService.Grant second = b.get();

            assertThat(first.consent().id()).isEqualTo(second.consent().id());
            assertThat(List.of(first.created(), second.created())).containsExactlyInAnyOrder(true, false);
        } finally {
            pool.shutdownNow();
        }
        assertThat(activeRows(user)).isEqualTo(1);
    }
}
