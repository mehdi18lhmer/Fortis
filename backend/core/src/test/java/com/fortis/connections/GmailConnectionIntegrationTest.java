package com.fortis.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.manyTimes;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fortis.common.Sha256;
import com.fortis.discovery.DiscoveryClient;
import com.fortis.discovery.DiscoveryWorker;
import com.fortis.discovery.ExtractionRequest;
import com.fortis.discovery.ExtractionResponse;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

import tools.jackson.databind.json.JsonMapper;

/**
 * The Gmail connection end to end against a FAKE Google (MockRestServiceServer on googleHttp):
 * no network, no real account. All emails, tokens and addresses are synthetic.
 * Run only this class: ./mvnw test -Dtest=GmailConnectionIntegrationTest
 */
@IntegrationTest
class GmailConnectionIntegrationTest {

    private static final String RETURN = "exp://127.0.0.1:8081/--/connect-gmail";
    private static final String REFRESH = "synthetic-refresh-token-1";
    private static final String ACCESS = "synthetic-access-token-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    @Qualifier("googleHttp")
    private RestTemplate googleHttp;

    @Autowired
    private GmailScanWorker scanWorker;

    @Autowired
    private DiscoveryWorker discoveryWorker;

    @Autowired
    private TokenVault vault;

    @MockitoBean
    private DiscoveryClient discovery;

    private MockRestServiceServer google;
    private UUID user;

    @BeforeEach
    void setUp() {
        google = MockRestServiceServer.bindTo(googleHttp).ignoreExpectOrder(true).build();
        user = TestUsers.create(jdbc);
        // Earlier tests may leave queued scans of their own users; this test only runs its user's.
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'GMAIL_SCAN_REQUESTED' AND processed_at IS NULL").update();
    }

    private void grantGmailConsent(UUID owner) {
        jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, scope_json, policy_version)
                        VALUES (:u, 'EMAIL_RECEIPT', 'DISCOVERY', '{"provider":"GMAIL"}', 'consent-v1-draft')""")
                .param("u", owner).update();
    }

    private String start(UUID owner) throws Exception {
        String body = mvc.perform(post("/v1/connections/email/start").with(TestUsers.as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"returnUri\": \"" + RETURN + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("authorizationUrl").asText();
    }

    private static String param(String url, String name) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
    }

    private void expectCodeExchange(String scope) {
        google.expect(once(), requestTo(GoogleClient.TOKEN)).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of("grant_type", "authorization_code", "code", "synthetic-code",
                        "client_secret", "test-client-secret")))
                .andRespond(withSuccess("""
                        {"access_token":"%s","refresh_token":"%s","expires_in":3599,"scope":"%s","token_type":"Bearer"}"""
                        .formatted(ACCESS, REFRESH, scope), MediaType.APPLICATION_JSON));
    }

    /** start -> Google -> callback, as the browser would. Returns the app link the browser is sent to. */
    private String connect(UUID owner) throws Exception {
        grantGmailConsent(owner);
        String state = param(start(owner), "state");
        expectCodeExchange(GmailSettings.SCOPE);
        google.expect(once(), requestTo(GoogleClient.GMAIL + "/profile"))
                .andExpect(header("Authorization", "Bearer " + ACCESS))
                .andRespond(withSuccess("{\"emailAddress\":\"synthetic.user@gmail.example\"}", MediaType.APPLICATION_JSON));
        return mvc.perform(get("/v1/connections/email/callback").param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
    }

    private UUID connectionId(UUID owner) {
        return jdbc.sql("SELECT id FROM connections WHERE user_id = :u AND revoked_at IS NULL")
                .param("u", owner).query(UUID.class).single();
    }

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String plainMessage(String id, String subject, String body) {
        return """
                {"id":"%s","internalDate":"1764806400000","payload":{"mimeType":"multipart/alternative",
                 "headers":[{"name":"From","value":"Synthetic Canva <billing@canva.example>"},{"name":"Subject","value":"%s"},
                            {"name":"To","value":"synthetic.user@gmail.example"}],
                 "parts":[{"mimeType":"text/plain","filename":"","body":{"data":"%s"}},
                          {"mimeType":"text/html","filename":"","body":{"data":"%s"}}]}}"""
                .formatted(id, subject, b64(body), b64("<p>html version</p>"));
    }

    // ---- start -------------------------------------------------------------------------------------

    @Test
    void connectingNeedsTheGmailConsentFirst() throws Exception {
        mvc.perform(post("/v1/connections/email/start").with(TestUsers.as(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"returnUri\": \"" + RETURN + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/consent-required"))
                .andExpect(jsonPath("$.sourceType").value("EMAIL_RECEIPT"));
    }

    @Test
    void theBrowserCanOnlyComeBackToTheAppsOwnLinks() throws Exception {
        grantGmailConsent(user);
        for (String bad : List.of("https://evil.example/steal", "exp://x?next=https://evil.example", "javascript:alert(1)",
                "ma.fortis.app://ok#frag", "exp://user@host")) {
            mvc.perform(post("/v1/connections/email/start").with(TestUsers.as(user))
                            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("returnUri", bad))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void startGivesGooglesReadOnlyConsentPageWithStateAndPkce() throws Exception {
        grantGmailConsent(user);
        String url = start(user);

        assertThat(url).startsWith(GoogleClient.AUTHORIZE);
        assertThat(param(url, "client_id")).isEqualTo("test-client.apps.googleusercontent.com");
        assertThat(UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst("scope"))
                .contains("gmail.readonly").doesNotContain("gmail.modify").doesNotContain("mail.google.com");
        assertThat(param(url, "code_challenge_method")).isEqualTo("S256");
        assertThat(param(url, "access_type")).isEqualTo("offline");
        String state = param(url, "state");
        // Only the hash of the state is stored, and the PKCE verifier matches the challenge sent.
        String verifier = jdbc.sql("SELECT code_verifier FROM oauth_states WHERE state_sha256 = :s")
                .param("s", Sha256.hex(state)).query(String.class).single();
        assertThat(ConnectionService.challenge(verifier)).isEqualTo(param(url, "code_challenge"));
        assertThat(jdbc.sql("SELECT count(*) FROM oauth_states WHERE state_sha256 = :s").param("s", state)
                .query(Integer.class).single()).isZero();
    }

    // ---- callback ----------------------------------------------------------------------------------

    @Test
    void theCallbackConnectsStoresTheTokenEncryptedAndQueuesAFirstScan() throws Exception {
        String back = connect(user);

        assertThat(back).isEqualTo(RETURN + "?gmail=connected");
        google.verify();
        var row = jdbc.sql("SELECT status, provider_account_id, encrypted_token_ref, scopes::text AS scopes FROM connections WHERE user_id = :u")
                .param("u", user).query().singleRow();
        assertThat(row).containsEntry("status", "ACTIVE").containsEntry("provider_account_id", "synthetic.user@gmail.example");
        assertThat((String) row.get("encrypted_token_ref")).startsWith("vault:v1:");
        assertThat((String) row.get("scopes")).contains("gmail.readonly");
        // Never in clear in the database; readable only through the vault, by its owner.
        byte[] ciphertext = jdbc.sql("SELECT ciphertext FROM connection_secrets WHERE user_id = :u").param("u", user)
                .query(byte[].class).single();
        assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain(REFRESH);
        assertThat(vault.read(user, (String) row.get("encrypted_token_ref"))).contains(REFRESH);
        assertThat(vault.read(TestUsers.create(jdbc), (String) row.get("encrypted_token_ref"))).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'GMAIL_SCAN_REQUESTED' AND payload ->> 'userId' = :u")
                .param("u", user.toString()).query(Integer.class).single()).isEqualTo(1);

        String list = mvc.perform(get("/v1/connections").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gmailAvailable").value(true))
                .andExpect(jsonPath("$.connections[0].provider").value("GMAIL"))
                .andExpect(jsonPath("$.connections[0].account").value("synthetic.user@gmail.example"))
                .andExpect(jsonPath("$.connections[0].status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain(REFRESH).doesNotContain(ACCESS).doesNotContain("vault:");
    }

    @Test
    void aStateWorksOnceAndOnlyBeforeItExpires() throws Exception {
        connect(user);
        String used = jdbc.sql("SELECT count(*) FROM oauth_states WHERE user_id = :u").param("u", user).query(Integer.class).single() == 0
                ? "gone" : "kept";
        assertThat(used).isEqualTo("gone");

        mvc.perform(get("/v1/connections/email/callback").param("state", "never-issued").param("code", "c"))
                .andExpect(status().isBadRequest());

        UUID other = TestUsers.create(jdbc);
        grantGmailConsent(other);
        String state = param(start(other), "state");
        jdbc.sql("UPDATE oauth_states SET created_at = now() - interval '1 hour', expires_at = now() - interval '1 minute' WHERE user_id = :u")
                .param("u", other).update();
        mvc.perform(get("/v1/connections/email/callback").param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT count(*) FROM connections WHERE user_id = :u").param("u", other).query(Integer.class).single()).isZero();
    }

    @Test
    void pressingCancelAtGoogleConnectsNothing() throws Exception {
        grantGmailConsent(user);
        String state = param(start(user), "state");
        String back = mvc.perform(get("/v1/connections/email/callback").param("state", state).param("error", "access_denied"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(back).isEqualTo(RETURN + "?gmail=denied");
        assertThat(jdbc.sql("SELECT count(*) FROM connections WHERE user_id = :u").param("u", user).query(Integer.class).single()).isZero();
    }

    @Test
    void uncheckingGmailOnGooglesPageKeepsNothingAndRevokesTheGrant() throws Exception {
        grantGmailConsent(user);
        String state = param(start(user), "state");
        expectCodeExchange("openid email");
        google.expect(once(), requestTo(GoogleClient.REVOKE)).andRespond(withSuccess());
        String back = mvc.perform(get("/v1/connections/email/callback").param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(back).isEqualTo(RETURN + "?gmail=denied");
        google.verify();
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :u").param("u", user).query(Integer.class).single()).isZero();
    }

    @Test
    void reconnectingReplacesTheOldConnection() throws Exception {
        connect(user);
        UUID first = connectionId(user);
        google.reset();
        google.expect(manyTimes(), requestTo(GoogleClient.REVOKE)).andRespond(withSuccess());
        String state = param(start(user), "state");
        expectCodeExchange(GmailSettings.SCOPE);
        google.expect(once(), requestTo(GoogleClient.GMAIL + "/profile"))
                .andRespond(withSuccess("{\"emailAddress\":\"synthetic.user@gmail.example\"}", MediaType.APPLICATION_JSON));
        mvc.perform(get("/v1/connections/email/callback").param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isFound());

        assertThat(connectionId(user)).isNotEqualTo(first);
        assertThat(jdbc.sql("SELECT status FROM connections WHERE id = :id").param("id", first).query(String.class).single()).isEqualTo("REVOKED");
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :u").param("u", user).query(Integer.class).single()).isEqualTo(1);
    }

    // ---- scan --------------------------------------------------------------------------------------

    private void expectRefresh() {
        google.expect(manyTimes(), requestTo(GoogleClient.TOKEN))
                .andExpect(content().formDataContains(Map.of("grant_type", "refresh_token", "refresh_token", REFRESH)))
                .andRespond(withSuccess("{\"access_token\":\"" + ACCESS + "\",\"expires_in\":3599}", MediaType.APPLICATION_JSON));
    }

    @Test
    void aScanTurnsNewBillingEmailsIntoReceiptsForTheDiscoveryAgentOnce() throws Exception {
        connect(user);
        google.reset();
        expectRefresh();
        google.expect(manyTimes(), requestTo(startsWith(GoogleClient.GMAIL + "/messages?")))
                .andExpect(header("Authorization", "Bearer " + ACCESS))
                .andRespond(withSuccess("{\"messages\":[{\"id\":\"m1\"},{\"id\":\"m2\"}]}", MediaType.APPLICATION_JSON));
        google.expect(once(), requestTo(GoogleClient.GMAIL + "/messages/m1?format=full"))
                .andRespond(withSuccess(plainMessage("m1", "Your Canva Pro receipt", "Canva Pro (monthly)\nTotal paid: 110.00 MAD\nNext billing date: 2027-01-15"),
                        MediaType.APPLICATION_JSON));
        google.expect(once(), requestTo(GoogleClient.GMAIL + "/messages/m2?format=full"))
                .andRespond(withSuccess("""
                        {"id":"m2","internalDate":"1764806500000","payload":{"mimeType":"text/html",
                         "headers":[{"name":"Subject","value":"Facture Netflix"}],
                         "body":{"data":"%s"}}}""".formatted(b64("<html><style>p{}</style><p>Netflix Standard</p><p>99,00 DH / mois</p></html>")),
                        MediaType.APPLICATION_JSON));

        assertThat(scanWorker.processDue()).isEqualTo(1);

        var receipts = jdbc.sql("""
                        SELECT e.source_type, e.connection_id, e.status, t.text FROM evidence e
                          JOIN evidence_texts t ON t.evidence_id = e.id WHERE e.user_id = :u ORDER BY e.captured_at""")
                .param("u", user).query().listOfRows();
        assertThat(receipts).hasSize(2);
        assertThat(receipts).allSatisfy(r -> assertThat(r).containsEntry("source_type", "EMAIL_RECEIPT").containsEntry("status", "RECEIVED"));
        assertThat((String) receipts.get(0).get("text")).contains("Subject: Your Canva Pro receipt").contains("110.00 MAD")
                .contains("From: Synthetic Canva").doesNotContain("billing@canva.example").doesNotContain("html version");
        assertThat((String) receipts.get(1).get("text")).contains("Netflix Standard").contains("99,00 DH").doesNotContain("<p>");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'EVIDENCE_RECEIVED' AND payload ->> 'userId' = :u")
                .param("u", user.toString()).query(Integer.class).single()).isEqualTo(2);
        var run = jdbc.sql("SELECT status, messages_seen, trigger FROM email_scan_runs WHERE user_id = :u").param("u", user).query().singleRow();
        assertThat(run).containsEntry("status", "COMPLETED").containsEntry("messages_seen", 2).containsEntry("trigger", "INITIAL");
        // The orchestrator: one finished GMAIL_SCAN run, and one RECEIPT run per new email, started by Gmail.
        assertThat(jdbc.sql("SELECT workflow || ':' || trigger || ':' || status FROM workflow_runs WHERE user_id = :u ORDER BY workflow")
                .param("u", user).query(String.class).list())
                .containsExactly("GMAIL_SCAN:INITIAL:COMPLETED", "RECEIPT:GMAIL:RUNNING", "RECEIPT:GMAIL:RUNNING");

        // A second scan sees the same ids: no message is fetched or stored again.
        google.reset();
        expectRefresh();
        google.expect(manyTimes(), requestTo(startsWith(GoogleClient.GMAIL + "/messages?")))
                .andRespond(withSuccess("{\"messages\":[{\"id\":\"m1\"},{\"id\":\"m2\"}]}", MediaType.APPLICATION_JSON));
        google.expect(never(), requestTo(startsWith(GoogleClient.GMAIL + "/messages/")));
        mvc.perform(post("/v1/connections/email/scan").with(TestUsers.as(user))).andExpect(status().isAccepted());
        scanWorker.processDue();
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :u").param("u", user).query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void anEmailReceiptGoesToTheDiscoveryAgentUnderTheEmailConsent() throws Exception {
        connect(user);
        google.reset();
        expectRefresh();
        google.expect(manyTimes(), requestTo(startsWith(GoogleClient.GMAIL + "/messages?")))
                .andRespond(withSuccess("{\"messages\":[{\"id\":\"m1\"}]}", MediaType.APPLICATION_JSON));
        google.expect(once(), requestTo(GoogleClient.GMAIL + "/messages/m1?format=full"))
                .andRespond(withSuccess(plainMessage("m1", "Receipt", "Canva Pro 110.00 MAD monthly"), MediaType.APPLICATION_JSON));
        scanWorker.processDue();
        when(discovery.extract(any())).thenReturn(new ExtractionResponse(ExtractionRequest.SCHEMA_VERSION, "req",
                ExtractionResponse.ABSTAINED, null, "NOT_A_SUBSCRIPTION_RECEIPT",
                new ExtractionResponse.AgentInfo("openai/gpt-oss-120b", "discovery-prompt-v1", "discovery-agent-test", 42)));

        // The user has ONLY the email consent (no DOCUMENT_UPLOAD): the email still goes to the agent,
        // as source EMAIL_RECEIPT, and its message ref records the outcome.
        discoveryWorker.processDue();

        ArgumentCaptor<ExtractionRequest> sent = ArgumentCaptor.forClass(ExtractionRequest.class);
        verify(discovery).extract(sent.capture());
        assertThat(sent.getValue().sourceType()).isEqualTo("EMAIL_RECEIPT");
        assertThat(jdbc.sql("SELECT outcome FROM email_message_refs WHERE user_id = :u").param("u", user).query(String.class).single())
                .isEqualTo("NOT_BILLING");
    }

    @Test
    void withoutTheConsentAScanReadsNothingFromGoogle() throws Exception {
        connect(user);
        google.reset();
        google.expect(never(), requestTo(startsWith("https://")));
        jdbc.sql("UPDATE consents SET revoked_at = now() WHERE user_id = :u").param("u", user).update();

        scanWorker.processDue();

        assertThat(jdbc.sql("SELECT status FROM connections WHERE user_id=:u").param("u",user).query(String.class).single()).isEqualTo("REVOKED");
        assertThat(jdbc.sql("SELECT count(*) FROM email_scan_runs WHERE user_id=:u AND status='RUNNING'").param("u",user).query(Integer.class).single()).isZero();
    }

    @Test
    void whenGoogleRefusesTheTokenTheConnectionAsksToReconnect() throws Exception {
        connect(user);
        google.reset();
        google.expect(manyTimes(), requestTo(GoogleClient.TOKEN))
                .andRespond(withBadRequest().body("{\"error\":\"invalid_grant\"}").contentType(MediaType.APPLICATION_JSON));

        scanWorker.processDue();

        assertThat(jdbc.sql("SELECT status FROM connections WHERE user_id = :u").param("u", user).query(String.class).single()).isEqualTo("ERROR");
        assertThat(jdbc.sql("SELECT error_code FROM email_scan_runs WHERE user_id = :u").param("u", user).query(String.class).single())
                .isEqualTo("TOKEN_REVOKED");
    }

    // ---- disconnect --------------------------------------------------------------------------------

    @Test
    void disconnectRevokesAtGoogleAndDeletesTheSecret() throws Exception {
        connect(user);
        UUID id = connectionId(user);
        google.reset();
        LinkedMultiValueMap<String, String> revokeForm = new LinkedMultiValueMap<>();
        revokeForm.add("token", REFRESH);
        google.expect(once(), requestTo(GoogleClient.REVOKE)).andExpect(content().formDataContains(Map.of("token", REFRESH)))
                .andRespond(withSuccess());

        mvc.perform(delete("/v1/connections/" + id).with(TestUsers.as(TestUsers.create(jdbc)))).andExpect(status().isNotFound());
        mvc.perform(delete("/v1/connections/" + id).with(TestUsers.as(user))).andExpect(status().isNoContent());
        mvc.perform(delete("/v1/connections/" + id).with(TestUsers.as(user))).andExpect(status().isNoContent());

        google.verify();
        var row = jdbc.sql("SELECT status, encrypted_token_ref, revoked_at FROM connections WHERE id = :id").param("id", id).query().singleRow();
        assertThat(row.get("status")).isEqualTo("REVOKED");
        assertThat(row.get("encrypted_token_ref")).isNull();
        assertThat(row.get("revoked_at")).isNotNull();
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :u").param("u", user).query(Integer.class).single()).isZero();
        mvc.perform(post("/v1/connections/email/scan").with(TestUsers.as(user))).andExpect(status().isNotFound());
    }

    @Test
    void connectionsAreNeverVisibleToAnotherUser() throws Exception {
        connect(user);
        mvc.perform(get("/v1/connections").with(TestUsers.as(TestUsers.create(jdbc))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connections").isEmpty());
        mvc.perform(get("/v1/connections")).andExpect(status().isUnauthorized());
    }
}
