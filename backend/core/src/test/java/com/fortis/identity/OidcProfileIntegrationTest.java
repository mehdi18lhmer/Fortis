package com.fortis.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.client.RestTemplate;

import com.fortis.support.TestcontainersConfiguration;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest(properties = {
        "fortis.oidc.issuer=https://FORTIS-TEST.eu.auth0.com",
        "fortis.oidc.audience=" + OidcProfileIntegrationTest.AUDIENCE,
        "fortis.oidc.client-id=" + OidcProfileIntegrationTest.CLIENT_ID
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ActiveProfiles({"test", "oidc"})
class OidcProfileIntegrationTest {

    static final String ISSUER = "https://fortis-test.eu.auth0.com/";
    static final String CLIENT_ID = "fortis-native-client";
    static final String AUDIENCE = "https://api.fortis.example";
    private static final RSAKey TRUSTED_KEY = signingKey();

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private JsonMapper json;

    @TestBean(name = "oidcProviderHttp", methodName = "mockProviderHttp")
    private RestTemplate providerHttp;

    static RestTemplate mockProviderHttp() {
        var http = new RestTemplate();
        var server = MockRestServiceServer.bindTo(http).ignoreExpectOrder(true).build();
        server.expect(ExpectedCount.manyTimes(), requestTo(ISSUER + ".well-known/openid-configuration"))
                .andRespond(withSuccess("""
                        {"issuer":"%s","jwks_uri":"%s.well-known/jwks.json"}
                        """.formatted(ISSUER, ISSUER), MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.manyTimes(), requestTo(ISSUER + ".well-known/jwks.json"))
                .andRespond(withSuccess(new JWKSet(TRUSTED_KEY.toPublicJWK()).toString(), MediaType.APPLICATION_JSON));
        return http;
    }

    @Test
    void sessionIsIdempotentAndProfilesAreIsolated() throws Exception {
        String aliceSubject = UUID.randomUUID().toString();
        String alice = sign(claims(aliceSubject), TRUSTED_KEY);
        String bob = token();
        mvc.perform(get("/v1/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/me").header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isUnauthorized());

        String aliceId = id(open(alice)
                .andExpect(jsonPath("$.issuer").value(ISSUER))
                .andExpect(jsonPath("$.audience[0]").value(AUDIENCE))
                .andExpect(jsonPath("$.expiresAt").isString())
                .andExpect(jsonPath("$.locale").value("en"))
                .andExpect(jsonPath("$.declaredInterests").isEmpty()));
        open(sign(claims(aliceSubject), TRUSTED_KEY)).andExpect(jsonPath("$.id").value(aliceId));
        open(bob).andExpect(jsonPath("$.id").value(not(aliceId)));

        String initialVersion = defaults(alice, aliceId);
        String updatedVersion = savedVersion(save(alice, initialVersion, """
                {"declaredInterests":[" Music ","Music"],"context":"Family plans",
                 "locale":"fr-MA","timezone":"Africa/Casablanca","defaultCurrency":"MAD"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locale").value("fr-MA"))
                .andExpect(jsonPath("$.timezone").value("Africa/Casablanca"))
                .andExpect(jsonPath("$.defaultCurrency").value("MAD"))
                .andExpect(jsonPath("$.declaredInterests.length()").value(1))
                .andExpect(jsonPath("$.declaredInterests[0]").value("Music"))
                .andExpect(jsonPath("$.context").value("Family plans")));
        save(alice, updatedVersion, """
                {"declaredInterests":["Music"],"context":"Family plans"}
                """).andExpect(status().isOk()).andExpect(jsonPath("$.preferenceVersion").value(updatedVersion));
        save(alice, initialVersion, """
                {"declaredInterests":["Travel"],"timezone":"UTC","defaultCurrency":"EUR"}
                """).andExpect(status().isConflict());
        save(alice, updatedVersion, """
                {"declaredInterests":["Travel"],"timezone":"Invalid/Zone"}
                """).andExpect(status().isBadRequest());
        save(alice, updatedVersion, """
                {"declaredInterests":["   "]}
                """).andExpect(status().isBadRequest());

        mvc.perform(get("/v1/me").header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(jsonPath("$.declaredInterests[0]").value("Music"))
                .andExpect(jsonPath("$.timezone").value("Africa/Casablanca"))
                .andExpect(jsonPath("$.defaultCurrency").value("MAD"));
        mvc.perform(get("/v1/me").header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.declaredInterests").isEmpty())
                .andExpect(jsonPath("$.locale").value(is("en")));
    }

    @Test
    void rejectsTokensThatFailSignatureOrClaimValidation() throws Exception {
        String subject = UUID.randomUUID().toString();
        Instant now = Instant.now();
        List<String> invalidTokens = List.of(
                "malformed-token",
                sign(claims(subject), signingKey()),
                sign(claims(subject).issuer("https://other.example"), TRUSTED_KEY),
                sign(claims(subject).issuer("https://fortis-test.eu.auth0.com"), TRUSTED_KEY),
                sign(claims(subject).issuer("HTTPS://fortis-test.eu.auth0.com/"), TRUSTED_KEY),
                sign(claims(subject).audience("mobile-client-id"), TRUSTED_KEY),
                sign(claims(subject).expirationTime(Date.from(now.minusSeconds(300))), TRUSTED_KEY),
                sign(claims(subject).expirationTime(null), TRUSTED_KEY),
                sign(claims(subject).issueTime(null), TRUSTED_KEY),
                sign(claims(subject).issueTime(Date.from(now.plusSeconds(300))), TRUSTED_KEY),
                sign(claims(subject).claim("azp", "other-client"), TRUSTED_KEY),
                sign(claims(subject).claim("azp", null), TRUSTED_KEY),
                sign(claims(subject).claim("https://fortis.app/connection_strategy", null), TRUSTED_KEY),
                sign(claims(subject).claim("https://fortis.app/connection_strategy", "passwordless"), TRUSTED_KEY),
                sign(claims(subject).claim("https://fortis.app/connection_strategy", "auth0")
                        .claim("https://fortis.app/email_verified", false), TRUSTED_KEY),
                sign(claims(subject).claim("https://fortis.app/email_verified", null), TRUSTED_KEY),
                sign(claims(subject).claim("https://fortis.app/email_verified", "true"), TRUSTED_KEY),
                sign(claims("service@clients"), TRUSTED_KEY),
                sign(claims(subject), TRUSTED_KEY, new JOSEObjectType("at+jwt")),
                sign(claims(subject), TRUSTED_KEY, null),
                sign(claims(subject).notBeforeTime(Date.from(now.plusSeconds(300))), TRUSTED_KEY),
                sign(claims(" "), TRUSTED_KEY));
        for (String token : invalidTokens) {
            mvc.perform(post("/v1/auth/session").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test
    void deletedAccountsCannotOpenAnotherSession() throws Exception {
        String token = token();
        UUID userId = UUID.fromString(id(open(token)));
        jdbc.sql("UPDATE users SET deleted_at = now() WHERE id = :id").param("id", userId).update();
        mvc.perform(post("/v1/auth/session").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/me").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void verifiedDatabaseConnectionTokenCanOpenASession() throws Exception {
        String databaseToken = sign(claims(UUID.randomUUID().toString())
                .claim("https://fortis.app/connection_strategy", "auth0"), TRUSTED_KEY);

        open(databaseToken).andExpect(status().isOk());
    }

    @Test
    void googleConnectionCanOpenASessionWithoutVerifiedEmail() throws Exception {
        String googleToken = sign(claims(UUID.randomUUID().toString())
                .claim("https://fortis.app/email_verified", false), TRUSTED_KEY);

        open(googleToken).andExpect(status().isOk());
    }

    @Test
    void signedInUsersCanSubmitReceiptsAndOnlyReadTheirOwn() throws Exception {
        String owner = token();
        String other = token();
        open(owner);
        open(other);

        String url = "/v1/evidence/receipts";
        String upload = """
                {"idempotencyKey":"google-fixture-1","text":"Canva Pro 110 MAD per month"}
                """;
        // Consent first (ARCHITECTURE.md §19.1): refused until the user allows Fortis to read receipts.
        mvc.perform(post(url).header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(upload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/consent-required"));
        mvc.perform(post("/v1/consents").header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"sourceType":"DOCUMENT_UPLOAD","purpose":"DISCOVERY","policyVersion":"consent-v1-draft"}
                                """))
                .andExpect(status().isCreated());

        var created = mvc.perform(post(url).header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(upload))
                .andExpect(status().isCreated());
        String receiptId = json.readTree(created.andReturn().getResponse().getContentAsString())
                .get("receiptId").asText();

        mvc.perform(post(url).header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON).content(upload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptId").value(receiptId));
        mvc.perform(get(url + "/" + receiptId).header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RECEIVED"));
        mvc.perform(get(url + "/" + receiptId).header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
    }

    @Test
    void concurrentProfileUpdatesDoNotOverwriteOneAnother() throws Exception {
        String token = token();
        String version = defaults(token, id(open(token)));
        var start = new CountDownLatch(1);
        try (var writers = Executors.newFixedThreadPool(2)) {
            var first = writers.submit(() -> {
                start.await();
                return save(token, version, """
                        {"declaredInterests":["Music"],"defaultCurrency":"MAD"}
                        """).andReturn().getResponse().getStatus();
            });
            var second = writers.submit(() -> {
                start.await();
                return save(token, version, """
                        {"declaredInterests":["Travel"],"defaultCurrency":"EUR"}
                        """).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
    }

    private ResultActions open(String token) throws Exception {
        return mvc.perform(post("/v1/auth/session").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk());
    }

    private String defaults(String token, String id) throws Exception {
        ResultActions profile = mvc.perform(get("/v1/me").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.locale").value("en"))
                .andExpect(jsonPath("$.timezone").value("UTC"))
                .andExpect(jsonPath("$.defaultCurrency").value("USD"))
                .andExpect(jsonPath("$.declaredInterests").isEmpty());
        String version = savedVersion(profile);
        assertThat(jdbc.sql("""
                SELECT preference_version FROM user_preferences
                 WHERE user_id = :id AND declared_interests = '[]'::jsonb AND context_json = '{}'::jsonb
                """).param("id", UUID.fromString(id)).query(String.class).single())
                .isEqualTo(version).isNotBlank();
        return version;
    }

    private String savedVersion(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString())
                .get("preferenceVersion").asText();
    }

    private ResultActions save(String token, String version, String payload) throws Exception {
        var body = (ObjectNode) json.readTree(payload);
        body.put("preferenceVersion", version);
        return mvc.perform(put("/v1/me/preferences").header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)));
    }

    private String id(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private static String token() throws JOSEException {
        return sign(claims(UUID.randomUUID().toString()), TRUSTED_KEY);
    }

    private static JWTClaimsSet.Builder claims(String subject) {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience(AUDIENCE).claim("azp", CLIENT_ID)
                .claim("https://fortis.app/connection_strategy", "google-oauth2")
                .claim("https://fortis.app/email_verified", true)
                .issueTime(Date.from(now.minusSeconds(10))).expirationTime(Date.from(now.plusSeconds(600)))
                .jwtID(UUID.randomUUID().toString());
    }

    private static String sign(JWTClaimsSet.Builder claims, RSAKey key) throws JOSEException {
        return sign(claims, key, JOSEObjectType.JWT);
    }

    private static String sign(JWTClaimsSet.Builder claims, RSAKey key, JOSEObjectType tokenType) throws JOSEException {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID())
                .type(tokenType).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static RSAKey signingKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test-key").generate();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Could not generate an OIDC fixture key", ex);
        }
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }
}
