package com.fortis.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.consent.ConsentRequest;
import com.fortis.consent.ConsentService;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

@IntegrationTest
@TestPropertySource(properties = {
        "fortis.forwarding.enabled=true",
        "fortis.forwarding.domain=receipts.example",
        "fortis.forwarding.webhook-secret=test-forwarding-webhook-secret-at-least-32-bytes"
})
class ForwardedEmailIntegrationTest {

    private static final String WEBHOOK_SECRET = "test-forwarding-webhook-secret-at-least-32-bytes";

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ForwardingService forwarding;

    @Autowired
    private ConsentService consents;

    private UUID user;
    private String address;

    @BeforeEach
    void setUp() {
        user = TestUsers.create(jdbc);
        consents.grant(user, new ConsentRequest("EMAIL_RECEIPT", "DISCOVERY",
                Map.of("provider", "FORWARDING"), "consent-v1-draft"));
        address = forwarding.enable(user).address();
    }

    @Test
    void signedForwardedReceiptIsAcceptedAndIdempotent() throws Exception {
        String body = """
                {"messageId":"provider-message-1","recipient":"%s","text":"Netflix monthly receipt"}"""
                .formatted(address);
        String sentAt = Long.toString(Instant.now().getEpochSecond());

        mvc.perform(post("/v1/webhooks/forwarded-email")
                        .header("X-Fortis-Sent-At", sentAt)
                        .header("X-Fortis-Signature", signature(sentAt, body))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true));

        mvc.perform(post("/v1/webhooks/forwarded-email")
                        .header("X-Fortis-Sent-At", sentAt)
                        .header("X-Fortis-Signature", signature(sentAt, body))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        assertThat(jdbc.sql("""
                        SELECT count(*) FROM evidence
                         WHERE user_id = :userId AND source_type = 'EMAIL_FORWARDING'
                        """)
                .param("userId", user)
                .query(Integer.class)
                .single()).isEqualTo(1);
    }

    @Test
    void invalidSignatureCannotCreateReceipt() throws Exception {
        String body = """
                {"messageId":"provider-message-2","recipient":"%s","text":"Netflix receipt"}"""
                .formatted(address);
        String sentAt = Long.toString(Instant.now().getEpochSecond());

        mvc.perform(post("/v1/webhooks/forwarded-email")
                        .header("X-Fortis-Sent-At", sentAt)
                        .header("X-Fortis-Signature", "sha256=" + "0".repeat(64))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());

        assertThat(jdbc.sql("SELECT count(*) FROM evidence WHERE user_id = :userId")
                .param("userId", user)
                .query(Integer.class)
                .single()).isZero();
    }

    @Test
    void expiredSignatureIsRejected() throws Exception {
        String body = """
                {"messageId":"provider-message-3","recipient":"%s","text":"Netflix receipt"}"""
                .formatted(address);
        String sentAt = Long.toString(Instant.now().minusSeconds(600).getEpochSecond());

        mvc.perform(post("/v1/webhooks/forwarded-email")
                        .header("X-Fortis-Sent-At", sentAt)
                        .header("X-Fortis-Signature", signature(sentAt, body))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
    }

    private static String signature(String sentAt, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((sentAt + ".").getBytes(StandardCharsets.US_ASCII));
        return "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
