package com.fortis.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import org.springframework.test.web.servlet.MockMvc;
import com.fortis.common.Sha256;
import com.fortis.discovery.DiscoveryClient;
import com.fortis.discovery.DiscoveryService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.mockito.Mockito.when;

/**
 * Outlook OAuth and explicit scans against synthetic Microsoft identity/Graph responses.
 * No Microsoft account or live network access is used.
 */
@IntegrationTest
class OutlookConnectionIntegrationTest {

    private static final String RETURN = "exp://127.0.0.1:8081/--/connect-outlook";
    private static final String ACCESS = "synthetic-outlook-access";
    private static final String ROTATED_REFRESH = "synthetic-outlook-refresh-rotated";
    private static final String MESSAGE_ID = "AAMkAGI1-immutable-message-id";
    private static final String TENANT = "12345678-1234-1234-1234-123456789012";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @Autowired
    @Qualifier("outlookHttp")
    private RestTemplate outlookHttp;

    @Autowired
    private TokenVault vault;

    @Autowired
    private OutlookScanWorker scanWorker;

    @Autowired
    private DiscoveryService discoveryService;

    @MockitoBean
    private DiscoveryClient discovery;

    @MockitoBean(name = "microsoftIdTokenDecoder")
    private JwtDecoder idTokenDecoder;

    private MockRestServiceServer microsoft;
    private UUID user;

    @BeforeEach
    void setUp() {
        microsoft = MockRestServiceServer.bindTo(outlookHttp).ignoreExpectOrder(true).build();
        user = TestUsers.create(jdbc);
        jdbc.sql("UPDATE outbox_events SET processed_at = now() WHERE event_type = 'OUTLOOK_SCAN_REQUESTED' AND processed_at IS NULL")
                .update();
    }

    private void grantConsent(UUID owner, String provider) {
        jdbc.sql("""
                        INSERT INTO consents (user_id, source_type, purpose, scope_json, policy_version)
                        VALUES (:u, 'EMAIL_RECEIPT', 'DISCOVERY', CAST(:scope AS jsonb), 'consent-v1-draft')""")
                .param("u", owner).param("scope", "{\"provider\":\"" + provider + "\"}").update();
    }

    private String start(UUID owner) throws Exception {
        String body = mvc.perform(post("/v1/connections/outlook/start").with(TestUsers.as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"returnUri\":\"" + RETURN + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("authorizationUrl").asText();
    }

    private static String param(String url, String name) {
        return UriComponentsBuilder.fromUriString(url).build().getQueryParams().getFirst(name);
    }

    private Jwt identityToken(String nonce) {
        Instant now = Instant.now();
        return Jwt.withTokenValue("synthetic-id-token")
                .header("alg", "RS256")
                .issuer("https://login.microsoftonline.com/" + TENANT + "/v2.0")
                .audience(List.of("test-microsoft-client"))
                .subject("synthetic-outlook-subject")
                .claim("tid", TENANT)
                .claim("nonce", nonce)
                .claim("email", "synthetic.outlook@example.test")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .build();
    }

    private String connect(UUID owner) throws Exception {
        grantConsent(owner, ConnectionRepository.OUTLOOK);
        String url = start(owner);
        String state = param(url, "state");
        String nonce = param(url, "nonce");
        String verifier = jdbc.sql("SELECT code_verifier FROM oauth_states WHERE state_sha256 = :s")
                .param("s", Sha256.hex(state)).query(String.class).single();
        when(idTokenDecoder.decode("synthetic-id-token")).thenReturn(identityToken(nonce));
        microsoft.expect(once(), requestTo(MicrosoftClient.TOKEN))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "authorization_code",
                        "code", "synthetic-code",
                        "code_verifier", verifier,
                        "redirect_uri", "http://localhost:8080/v1/connections/outlook/callback",
                        "client_secret", "test-microsoft-secret")))
                .andRespond(withSuccess("""
                        {"access_token":"synthetic-outlook-initial-access","refresh_token":"synthetic-outlook-refresh",
                         "expires_in":3599,"scope":"openid profile email offline_access %s","token_type":"Bearer",
                         "id_token":"synthetic-id-token"}""".formatted(MicrosoftClient.MAIL_READ), MediaType.APPLICATION_JSON));
        String back = mvc.perform(get("/v1/connections/outlook/callback")
                        .param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(back).isEqualTo(RETURN + "?outlook=connected");
        return back;
    }

    private void expectRefresh(String oldRefresh, String nextRefresh) {
        microsoft.expect(once(), requestTo(MicrosoftClient.TOKEN))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "refresh_token",
                        "refresh_token", oldRefresh,
                        "client_secret", "test-microsoft-secret")))
                .andRespond(withSuccess("""
                        {"access_token":"%s","refresh_token":"%s","expires_in":3599,
                         "scope":"%s","token_type":"Bearer"}"""
                        .formatted(ACCESS, nextRefresh, MicrosoftClient.MAIL_READ), MediaType.APPLICATION_JSON));
    }

    private void expectInboxSearches() {
        microsoft.expect(times(12), requestTo(startsWith(MicrosoftClient.GRAPH + "/me/mailFolders/inbox/messages?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + ACCESS))
                .andExpect(header("Prefer", "IdType=\"ImmutableId\""))
                .andRespond(withSuccess("""
                        {"value":[{"id":"%s","receivedDateTime":"%s"}]}"""
                        .formatted(MESSAGE_ID, Instant.now().minusSeconds(86_400)), MediaType.APPLICATION_JSON));
    }

    private void expectMessageFetch() {
        microsoft.expect(once(), requestTo(startsWith(MicrosoftClient.GRAPH + "/me/messages/")))
                .andExpect(header("Authorization", "Bearer " + ACCESS))
                .andExpect(header("Prefer", "IdType=\"ImmutableId\", outlook.body-content-type=\"text\""))
                .andRespond(withSuccess("""
                        {"id":"%s","subject":"Subscription receipt",
                         "receivedDateTime":"%s",
                         "from":{"emailAddress":{"name":"Synthetic Service"}},
                         "body":{"contentType":"text","content":"Monthly subscription invoice. Total: 99.00 MAD."}}"""
                        .formatted(MESSAGE_ID, Instant.now().minusSeconds(86_400)), MediaType.APPLICATION_JSON));
    }

    @Test
    void outlookRequiresProviderConsentAndUsesNonceBoundSingleUsePkceState() throws Exception {
        grantConsent(user, ConnectionRepository.GMAIL);
        mvc.perform(post("/v1/connections/outlook/start").with(TestUsers.as(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"returnUri\":\"" + RETURN + "\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.sourceType").value("EMAIL_RECEIPT"));

        grantConsent(user, ConnectionRepository.OUTLOOK);
        String url = start(user);
        assertThat(url).startsWith(MicrosoftClient.AUTHORIZE);
        assertThat(param(url, "scope")).contains("Mail.Read").contains("offline_access");
        assertThat(param(url, "code_challenge_method")).isEqualTo("S256");
        String state = param(url, "state");
        String nonce = param(url, "nonce");
        assertThat(nonce).isNotBlank();
        Map<String, Object> pending = jdbc.sql("""
                        SELECT code_verifier, oidc_nonce FROM oauth_states WHERE state_sha256 = :s AND provider = 'OUTLOOK'""")
                .param("s", Sha256.hex(state)).query().singleRow();
        assertThat(ConnectionService.challenge((String) pending.get("code_verifier")))
                .isEqualTo(param(url, "code_challenge"));
        assertThat(pending.get("oidc_nonce")).isEqualTo(nonce);

        String adminState = param(start(user), "state");
        String adminReturn = mvc.perform(get("/v1/connections/outlook/callback")
                        .param("state", adminState)
                        .param("error", "access_denied")
                        .param("error_subcode", "admin_consent_required"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(adminReturn).isEqualTo(RETURN + "?outlook=admin_required");
        mvc.perform(get("/v1/connections/outlook/callback").param("state", adminState).param("code", "replay"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void callbackRejectsAnIdTokenWithTheWrongNonce() throws Exception {
        grantConsent(user, ConnectionRepository.OUTLOOK);
        String url = start(user);
        String state = param(url, "state");
        String nonce = param(url, "nonce");
        String verifier = jdbc.sql("SELECT code_verifier FROM oauth_states WHERE state_sha256 = :s")
                .param("s", Sha256.hex(state)).query(String.class).single();
        when(idTokenDecoder.decode(anyString())).thenReturn(identityToken(nonce + "-mismatch"));
        microsoft.expect(once(), requestTo(MicrosoftClient.TOKEN))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(Map.of(
                        "grant_type", "authorization_code",
                        "code", "synthetic-code",
                        "code_verifier", verifier)))
                .andRespond(withSuccess("""
                        {"access_token":"synthetic-outlook-access","refresh_token":"synthetic-outlook-refresh",
                         "expires_in":3599,"scope":"%s","token_type":"Bearer",
                         "id_token":"synthetic-id-token"}""".formatted(MicrosoftClient.MAIL_READ), MediaType.APPLICATION_JSON));

        String back = mvc.perform(get("/v1/connections/outlook/callback")
                        .param("state", state).param("code", "synthetic-code"))
                .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertThat(back).isEqualTo(RETURN + "?outlook=failed");
        assertThat(jdbc.sql("SELECT count(*) FROM connections WHERE user_id = :u AND provider = 'OUTLOOK'")
                .param("u", user).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :u")
                .param("u", user).query(Integer.class).single()).isZero();
    }

    @Test
    void connectionQueuesNoInitialScanAndManualScansDeduplicateImmutableMessages() throws Exception {
        connect(user);
        UUID connectionId = jdbc.sql("SELECT id FROM connections WHERE user_id = :u AND provider = 'OUTLOOK' AND revoked_at IS NULL")
                .param("u", user).query(UUID.class).single();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE event_type = 'OUTLOOK_SCAN_REQUESTED' AND payload ->> 'userId' = :u")
                .param("u", user.toString()).query(Integer.class).single()).isZero();
        assertThat(vault.read(user, jdbc.sql("SELECT encrypted_token_ref FROM connections WHERE id = :id")
                .param("id", connectionId).query(String.class).single())).contains("synthetic-outlook-refresh");

        mvc.perform(get("/v1/connections").with(TestUsers.as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outlookAvailable").value(true))
                .andExpect(jsonPath("$.connections[0].provider").value("OUTLOOK"))
                .andExpect(jsonPath("$.connections[0].account").value("synthetic.outlook@example.test"))
                .andExpect(jsonPath("$.connections[0].status").value("ACTIVE"));
        mvc.perform(get("/v1/connections").with(TestUsers.as(TestUsers.create(jdbc))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connections").isEmpty());

        microsoft.reset();
        expectRefresh("synthetic-outlook-refresh", ROTATED_REFRESH);
        expectInboxSearches();
        expectMessageFetch();
        mvc.perform(post("/v1/connections/outlook/scan").with(TestUsers.as(user)))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.connectionId").value(connectionId.toString()));
        assertThat(scanWorker.processDue()).isEqualTo(1);
        microsoft.verify();

        assertThat(jdbc.sql("SELECT count(*) FROM email_message_refs WHERE connection_id = :c AND provider_message_id = :m")
                .param("c", connectionId).param("m", MESSAGE_ID).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :u AND connection_id = :c AND source_type = 'EMAIL_RECEIPT'")
                .param("u", user).param("c", connectionId).query(Integer.class).single()).isEqualTo(1);
        assertThat(vault.read(user, jdbc.sql("SELECT encrypted_token_ref FROM connections WHERE id = :id")
                .param("id", connectionId).query(String.class).single())).contains(ROTATED_REFRESH);
        assertThat(jdbc.sql("SELECT trigger FROM email_scan_runs WHERE user_id = :u")
                .param("u", user).query(String.class).single()).isEqualTo("MANUAL");

        microsoft.reset();
        expectRefresh(ROTATED_REFRESH, "synthetic-outlook-refresh-rotated-again");
        expectInboxSearches();
        mvc.perform(post("/v1/connections/outlook/scan").with(TestUsers.as(user))).andExpect(status().isAccepted());
        scanWorker.processDue();
        microsoft.verify();
        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :u AND connection_id = :c")
                .param("u", user).param("c", connectionId).query(Integer.class).single()).isEqualTo(1);

        grantConsent(user, ConnectionRepository.GMAIL);
        jdbc.sql("""
                        UPDATE consents SET revoked_at = now()
                         WHERE user_id = :u AND scope_json->>'provider' = 'OUTLOOK' AND revoked_at IS NULL""")
                .param("u", user).update();
        UUID evidenceId = jdbc.sql("SELECT id FROM evidence WHERE user_id = :u AND connection_id = :c")
                .param("u", user).param("c", connectionId).query(UUID.class).single();
        assertThat(discoveryService.process(user, evidenceId)).isEqualTo(DiscoveryService.Outcome.CONSENT_MISSING);
        verifyNoInteractions(discovery);
        assertThat(jdbc.sql("SELECT status FROM evidence WHERE id = :id").param("id", evidenceId)
                .query(String.class).single()).isEqualTo("INVALID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONSENT_MISSING", "CONNECTION_CHANGED", "TOKEN_REVOKED"})
    void authorizationChangesDuringSearchStopFurtherGraphRequests(String reason) throws Exception {
        connect(user);
        UUID connectionId = jdbc.sql("SELECT id FROM connections WHERE user_id = :u AND provider = 'OUTLOOK'")
                .param("u", user).query(UUID.class).single();

        microsoft.reset();
        expectRefresh("synthetic-outlook-refresh", ROTATED_REFRESH);
        microsoft.expect(once(), requestTo(startsWith(MicrosoftClient.GRAPH + "/me/mailFolders/inbox/messages?")))
                .andRespond(request -> {
                    switch (reason) {
                        case "CONSENT_MISSING" -> jdbc.sql("""
                                UPDATE consents SET revoked_at = now()
                                 WHERE user_id = :u AND scope_json ->> 'provider' = 'OUTLOOK'
                                """).param("u", user).update();
                        case "CONNECTION_CHANGED" -> jdbc.sql("""
                                UPDATE connections SET revoked_at = now(), status = 'REVOKED',
                                       encrypted_token_ref = NULL WHERE id = :id
                                """).param("id", connectionId).update();
                        case "TOKEN_REVOKED" -> vault.delete(user, jdbc.sql("""
                                SELECT encrypted_token_ref FROM connections WHERE id = :id
                                """).param("id", connectionId).query(String.class).single());
                        default -> throw new AssertionError(reason);
                    }
                    return withSuccess("{\"value\":[]}", MediaType.APPLICATION_JSON).createResponse(request);
                });

        for (int request = 0; request < 2; request++) {
            mvc.perform(post("/v1/connections/outlook/scan").with(TestUsers.as(user)))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(get("/v1/connections").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.outlookScanPending").value(true));

        assertThat(scanWorker.processDue()).isEqualTo(1);
        microsoft.verify();
        assertThat(jdbc.sql("""
                        SELECT error_code FROM email_scan_runs WHERE connection_id = :id AND status = 'CANCELLED'
                        """).param("id", connectionId).query(String.class).single()).isEqualTo(reason);
        mvc.perform(get("/v1/connections").with(TestUsers.as(user)))
                .andExpect(jsonPath("$.outlookScanPending").value(false));
    }

    @Test
    void anotherUserCannotStartScanOrSeeTheOutlookConnection() throws Exception {
        connect(user);
        UUID other = TestUsers.create(jdbc);
        mvc.perform(get("/v1/connections").with(TestUsers.as(other)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connections").isEmpty());
        mvc.perform(post("/v1/connections/outlook/scan").with(TestUsers.as(other)))
                .andExpect(status().isForbidden());
    }
}
