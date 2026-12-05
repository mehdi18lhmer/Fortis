package com.fortis.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * GET /v1/privacy/export (ARCHITECTURE.md §11.1). All data is synthetic.
 * Run only this class: ./mvnw test -Dtest=PrivacyExportIntegrationTest
 */
@IntegrationTest
class PrivacyExportIntegrationTest {

    private static final String URL = "/v1/privacy/export";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    private PrivacyExportRepository repository;

    private UUID user;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
    }

    private JsonNode export(UUID asUser) throws Exception {
        String body = mvc.perform(get(URL).with(TestUsers.as(asUser)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private UUID subscription(UUID owner, String merchant, String amount) {
        UUID m = jdbc.sql("INSERT INTO merchants (normalized_name) VALUES (:n) RETURNING id")
                .param("n", merchant + " " + UUID.randomUUID()).query(UUID.class).single();
        return jdbc.sql("""
                        INSERT INTO subscriptions (user_id, merchant_id, plan, state, amount, currency, billing_cycle)
                        VALUES (:u, :m, 'Synthetic Plan', 'LIKELY', CAST(:a AS numeric), 'MAD', 'MONTHLY')
                        RETURNING id""")
                .param("u", owner).param("m", m).param("a", amount).query(UUID.class).single();
    }

    private UUID receipt(UUID owner, String text) {
        UUID id = jdbc.sql("""
                        INSERT INTO evidence (user_id, source_type, event_type, status, captured_at, evidence_ref)
                        VALUES (:u, 'PASTED_TEXT', 'SUBSCRIPTION_CLAIM', 'EXTRACTED', now(), 'synthetic') RETURNING id""")
                .param("u", owner).query(UUID.class).single();
        jdbc.sql("INSERT INTO evidence_texts (evidence_id, user_id, text) VALUES (:id, :u, :t)")
                .param("id", id).param("u", owner).param("t", text).update();
        return id;
    }

    @Test
    void exportsEveryPartOfTheUsersDataInOneDocument() throws Exception {
        UUID sub = subscription(user, "Synthetic Spotify", "59.99");
        receipt(user, "Synthetic receipt: Spotify Premium 59.99 MAD");
        TestUsers.grantReceiptConsent(jdbc, user);

        JsonNode export = export(user);

        assertThat(export.get("formatVersion").asText()).isEqualTo(PrivacyExportRepository.FORMAT_VERSION);
        assertThat(export.get("exportedAt").asText()).isNotBlank();
        for (String section : PrivacyExportRepository.sectionNames()) {
            assertThat(export.has(section)).as(section).isTrue();
        }
        assertThat(export.get("profile").get("id").asText()).isEqualTo(user.toString());
        JsonNode subscription = export.get("subscriptions").get(0);
        assertThat(subscription.get("id").asText()).isEqualTo(sub.toString());
        assertThat(subscription.get("merchant").asText()).startsWith("Synthetic Spotify");
        // Money is an exact decimal string, never a float.
        assertThat(subscription.get("amount").isString()).isTrue();
        assertThat(subscription.get("amount").asText()).startsWith("59.99");
        assertThat(export.get("receipts").get(0).get("text").asText()).contains("Spotify Premium 59.99 MAD");
        assertThat(export.get("consents").get(0).get("sourceType").asText()).isEqualTo("DOCUMENT_UPLOAD");
        // Empty parts are empty lists, not missing or null.
        assertThat(export.get("chatMessages").isArray()).isTrue();
        assertThat(export.get("chatMessages").size()).isZero();
    }

    @Test
    void anotherUsersDataIsNeverIncluded() throws Exception {
        UUID other = TestUsers.create(jdbc);
        subscription(other, "Their Netflix", "99.00");
        receipt(other, "Their private receipt text");
        subscription(user, "My Canva", "110.00");

        String body = export(user).toString();

        assertThat(body).contains("My Canva").doesNotContain("Their Netflix").doesNotContain("Their private receipt");
    }

    @Test
    void anEmptyAccountExportsEmptyLists() throws Exception {
        JsonNode export = export(user);
        assertThat(export.get("subscriptions").isArray()).isTrue();
        assertThat(export.get("subscriptions").size()).isZero();
        assertThat(export.get("preferences").isNull()).isTrue();
    }

    @Test
    void secretsAndInternalReferencesAreLeftOut() throws Exception {
        jdbc.sql("""
                        INSERT INTO connections (user_id, provider, provider_account_id, status, encrypted_token_ref, sync_cursor)
                        VALUES (:u, 'GMAIL', 'synthetic-account', 'ACTIVE', 'vault://secret-token-ref', 'cursor-123')""")
                .param("u", user).update();

        JsonNode export = export(user);

        JsonNode connection = export.get("connections").get(0);
        assertThat(connection.get("provider").asText()).isEqualTo("GMAIL");
        assertThat(export.toString()).doesNotContain("vault://secret-token-ref").doesNotContain("cursor-123")
                .doesNotContain("identity_ref").doesNotContain("test-" + user);
    }

    @Test
    void draftValueLabelsAndDraftSuggestionsStayWithheldLikeInTheApp() throws Exception {
        UUID sub = subscription(user, "Synthetic Disney", "1299.00");
        jdbc.sql("""
                        INSERT INTO value_assessments (user_id, subscription_id, level, evidence_quality, usage_missing, policy_version)
                        VALUES (:u, :s, 'LOW', 'PARTIAL', true, 'value-v1-draft')""")
                .param("u", user).param("s", sub).update();
        for (String status : List.of("DRAFT", "PRESENTED", "EXPIRED")) {
            jdbc.sql("""
                            INSERT INTO recommendations (user_id, subscription_id, action, explanation, reason_codes, policy_version, status)
                            VALUES (:u, :s, 'REVIEW', :e, '["SYNTHETIC"]', 'value-v1', :st)""")
                    .param("u", user).param("s", sub).param("e", status + " explanation").param("st", status).update();
        }

        JsonNode export = export(user);

        JsonNode assessment = export.get("valueAssessments").get(0);
        assertThat(assessment.get("level").isNull()).isTrue();
        assertThat(assessment.get("evidenceQuality").isNull()).isTrue();
        assertThat(assessment.get("withheldReason").asText()).isEqualTo("POLICY_NOT_APPROVED");
        // No policy version is approved: no suggestion was ever shown, so none is exported — not even
        // one that expired or was marked presented.
        assertThat(export.get("recommendations").size()).isZero();

        // Once the team approves those versions, the level and the non-draft suggestions are exported.
        JsonNode approved = json.readTree(repository.export(user, Instant.now(), List.of("value-v1-draft", "value-v1")));
        assertThat(approved.get("valueAssessments").get(0).get("level").asText()).isEqualTo("LOW");
        assertThat(approved.get("valueAssessments").get(0).get("withheldReason").isNull()).isTrue();
        assertThat(approved.get("recommendations").size()).isEqualTo(2);
        assertThat(approved.get("recommendations").toString()).doesNotContain("DRAFT explanation");
    }

    @Test
    void listsAreInTimeOrder() throws Exception {
        jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, policy_version, granted_at, revoked_at)
                        VALUES (:u, 'EMAIL_RECEIPT', 'DISCOVERY', 'consent-v1-draft', TIMESTAMPTZ '2026-03-01 10:00Z', TIMESTAMPTZ '2026-03-02 10:00Z'),
                               (:u, 'DOCUMENT_UPLOAD', 'DISCOVERY', 'consent-v1-draft', TIMESTAMPTZ '2026-01-01 10:00Z', TIMESTAMPTZ '2026-01-02 10:00Z'),
                               (:u, 'ANDROID_USAGE', 'USAGE_MONITORING', 'consent-v1-draft', TIMESTAMPTZ '2026-02-01 10:00Z', TIMESTAMPTZ '2026-02-02 10:00Z')""")
                .param("u", user).update();

        JsonNode consents = export(user).get("consents");

        assertThat(List.of(consents.get(0).get("sourceType").asText(), consents.get(1).get("sourceType").asText(),
                consents.get(2).get("sourceType").asText()))
                .containsExactly("DOCUMENT_UPLOAD", "ANDROID_USAGE", "EMAIL_RECEIPT");
    }

    @Test
    void isPersonalDataSoItNeedsLoginAndIsNeverCached() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("attachment; filename=\"fortis-export-")));
    }
}
