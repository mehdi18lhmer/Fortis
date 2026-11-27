package com.fortis.ingestion;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Tests the HTTP layer only (@WebMvcTest starts just the web part of Spring, not the whole app).
 * MockMvc sends fake HTTP requests without opening a real port.
 */
@WebMvcTest(ReceiptController.class)
class ReceiptControllerTest {

    private static final String URL = "/v1/evidence/receipts";

    @Autowired
    private MockMvc mvc;

    private org.springframework.test.web.servlet.ResultActions send(String json) throws Exception {
        return mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void validReceiptIsAccepted() throws Exception {
        send("""
                {"idempotencyKey": "test-key-001", "text": "Canva Pro 110 MAD per month"}
                """)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.idempotencyKey").value("test-key-001"))
                .andExpect(jsonPath("$.text").value("Canva Pro 110 MAD per month"));
    }

    @ParameterizedTest(name = "rejects {0}")
    @ValueSource(strings = {
            // missing key
            """
            {"text": "Canva Pro 110 MAD per month"}""",
            // blank key
            """
            {"idempotencyKey": "        ", "text": "Canva Pro"}""",
            // key too short (7 characters)
            """
            {"idempotencyKey": "abc1234", "text": "Canva Pro"}""",
            // key with a forbidden character (space)
            """
            {"idempotencyKey": "test key 001", "text": "Canva Pro"}""",
            // missing text
            """
            {"idempotencyKey": "test-key-001"}""",
            // empty text
            """
            {"idempotencyKey": "test-key-001", "text": ""}""",
            // text that is only spaces
            """
            {"idempotencyKey": "test-key-001", "text": "   "}"""
    })
    void invalidInputIsRejectedWith400(String json) throws Exception {
        send(json)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void keyAtTheLimitsIsAccepted() throws Exception {
        String key8 = "a".repeat(ReceiptRequest.KEY_MIN_LENGTH);
        String key100 = "a".repeat(ReceiptRequest.KEY_MAX_LENGTH);
        send("{\"idempotencyKey\": \"" + key8 + "\", \"text\": \"x\"}").andExpect(status().isOk());
        send("{\"idempotencyKey\": \"" + key100 + "\", \"text\": \"x\"}").andExpect(status().isOk());
        send("{\"idempotencyKey\": \"" + key100 + "a\", \"text\": \"x\"}").andExpect(status().isBadRequest());
    }

    @Test
    void textAtTheLimitIsAcceptedAndOneMoreCharacterIsRejected() throws Exception {
        String maxText = "a".repeat(ReceiptRequest.TEXT_MAX_LENGTH);
        send("{\"idempotencyKey\": \"test-key-001\", \"text\": \"" + maxText + "\"}").andExpect(status().isOk());
        send("{\"idempotencyKey\": \"test-key-001\", \"text\": \"" + maxText + "a\"}").andExpect(status().isBadRequest());
    }

    @Test
    void brokenJsonIsRejectedWith400() throws Exception {
        send("{\"idempotencyKey\": ").andExpect(status().isBadRequest());
    }

    @Test
    void wrongContentTypeIsRejectedWith415() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.TEXT_PLAIN).content("Canva Pro 110 MAD"))
                .andExpect(status().isUnsupportedMediaType());
    }
}
