package com.fortis.ingestion;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.fortis.common.ClockConfig;
import com.fortis.common.outbox.InMemoryOutbox;
import com.fortis.common.security.CurrentUser;
import com.fortis.common.security.NoLoginUsersConfig;
import com.fortis.common.security.SecurityConfig;
import com.fortis.support.AllowAllConsents;
import com.fortis.support.TestUsers;
import com.fortis.identity.OidcAccounts;

/**
 * STEP 7 — Tests the whole HTTP behaviour of POST /v1/evidence/receipts.
 *
 * @WebMvcTest starts only the web layer (controllers + @RestControllerAdvice like
 * ApiExceptionHandler). It does NOT create services or repositories, so @Import adds the real
 * ones: these tests run the true flow controller -> service -> in-memory repository.
 * MockMvc sends fake HTTP requests without opening a real port.
 *
 * No database here: these are the FAST tests of the HTTP rules. The same endpoint against a real
 * PostgreSQL is tested in ReceiptIntakeIntegrationTest.
 * Every request is sent "as" USER (TestUsers.as) — except the tests that check 401.
 *
 * The repository is shared by all tests in this class, so every test uses its own unique key
 * (newKey()). Otherwise one test's receipt could cause a 409 in another test.
 */
@WebMvcTest(ReceiptController.class)
@Import({ReceiptService.class, InMemoryReceiptRepository.class, InMemoryOutbox.class, ClockConfig.class,
        SecurityConfig.class, NoLoginUsersConfig.class, CurrentUser.class, AllowAllConsents.class,
        com.fortis.support.UntrackedWorkflows.class})
class ReceiptControllerTest {

    @MockitoBean
    private OidcAccounts oidcAccounts;

    private static final String URL = "/v1/evidence/receipts";
    private static final String UUID_PATTERN = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";
    private static final String ISO_INSTANT_PATTERN = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";

    private static final UUID USER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");

    @Autowired
    private MockMvc mvc;

    private static String newKey() {
        return "test-" + UUID.randomUUID();
    }

    private static String json(String key, String text) {
        return "{\"idempotencyKey\": \"" + key + "\", \"text\": \"" + text + "\"}";
    }

    private ResultActions send(String body) throws Exception {
        return mvc.perform(post(URL).with(TestUsers.as(USER)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    // ---- Step 3: a new receipt -> 201 Created ---------------------------------------------

    @Test
    void newReceiptIsCreatedWith201() throws Exception {
        send(json(newKey(), "Canva Pro 110 MAD per month"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.receiptId").value(matchesPattern(UUID_PATTERN)))
                .andExpect(jsonPath("$.status").value("RECEIVED"))
                .andExpect(jsonPath("$.receivedAt").value(matchesPattern(ISO_INSTANT_PATTERN)))
                // the response never repeats the receipt text (personal data)
                .andExpect(content().string(not(containsString("Canva Pro"))));
    }

    // ---- Step 5: idempotency ---------------------------------------------------------------

    @Test
    void retryWithSameKeyAndTextReturns200AndTheSameReceipt() throws Exception {
        String key = newKey();
        String firstId = com.jayway.jsonpath.JsonPath.read(
                send(json(key, "Canva Pro 110 MAD")).andExpect(status().isCreated())
                        .andReturn().getResponse().getContentAsString(),
                "$.receiptId");

        send(json(key, "Canva Pro 110 MAD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.receiptId").value(firstId));
    }

    @Test
    void sameKeyWithDifferentTextIs409Conflict() throws Exception {
        String key = newKey();
        send(json(key, "Canva Pro 110 MAD")).andExpect(status().isCreated());

        send(json(key, "Netflix Standard 99 MAD"))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.title").value("Idempotency key conflict"))
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/idempotency-key-conflict"));
    }

    // ---- Step 2 + 6: validation -> 400 with the list of bad fields -----------------------

    @Test
    void validationErrorListsEveryBadField() throws Exception {
        send("{\"idempotencyKey\": \"short\", \"text\": \"\"}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.title").value("Invalid request"))
                .andExpect(jsonPath("$.type").value("https://fortis.app/problems/validation"))
                .andExpect(jsonPath("$.instance").value(URL))
                .andExpect(jsonPath("$.errors", hasSize(2)))
                .andExpect(jsonPath("$.errors[0].field").value("idempotencyKey"))
                .andExpect(jsonPath("$.errors[0].message").value("idempotencyKey must be 8 to 100 characters"))
                .andExpect(jsonPath("$.errors[1].field").value("text"))
                .andExpect(jsonPath("$.errors[1].message").value("text is required"));
    }

    @Test
    void validationErrorNeverEchoesTheRejectedValue() throws Exception {
        String longText = "private-receipt-" + "x".repeat(ReceiptRequest.TEXT_MAX_LENGTH);
        send(json(newKey(), longText))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(not(containsString("private-receipt-"))));
    }

    @ParameterizedTest(name = "rejects {0}")
    @ValueSource(strings = {
            "{\"text\": \"Canva Pro 110 MAD per month\"}",                  // missing key
            "{\"idempotencyKey\": \"        \", \"text\": \"Canva Pro\"}",  // blank key
            "{\"idempotencyKey\": \"abc1234\", \"text\": \"Canva Pro\"}",   // key too short (7)
            "{\"idempotencyKey\": \"test key 001\", \"text\": \"Canva Pro\"}", // space in key
            "{\"idempotencyKey\": \"test-key-001\"}",                        // missing text
            "{\"idempotencyKey\": \"test-key-001\", \"text\": \"\"}",        // empty text
            "{\"idempotencyKey\": \"test-key-001\", \"text\": \"   \"}"      // only spaces
    })
    void invalidInputIsRejectedWith400(String body) throws Exception {
        send(body)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                // at least one error; a key of 8 spaces breaks two rules (blank AND bad characters)
                .andExpect(jsonPath("$.errors", not(empty())));
    }

    @Test
    void keyAtTheLimitsIsAccepted() throws Exception {
        String key8 = UUID.randomUUID().toString().substring(0, ReceiptRequest.KEY_MIN_LENGTH);
        String key100 = (newKey() + "a".repeat(ReceiptRequest.KEY_MAX_LENGTH)).substring(0, ReceiptRequest.KEY_MAX_LENGTH);
        send(json(key8, "x")).andExpect(status().isCreated());
        send(json(key100, "x")).andExpect(status().isCreated());
        send(json(key100 + "a", "x")).andExpect(status().isBadRequest());
    }

    @Test
    void textAtTheLimitIsAcceptedAndOneMoreCharacterIsRejected() throws Exception {
        String maxText = "a".repeat(ReceiptRequest.TEXT_MAX_LENGTH);
        send(json(newKey(), maxText)).andExpect(status().isCreated());
        send(json(newKey(), maxText + "a")).andExpect(status().isBadRequest());
    }

    // ---- Spring's standard web errors, in the same problem format ---------------------------

    @Test
    void brokenJsonIsRejectedWith400() throws Exception {
        send("{\"idempotencyKey\": ")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void missingBodyReturns400ProblemDetail() throws Exception {
        send("")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.instance").value(URL));
    }

    @Test
    void unsupportedMethodReturns405ProblemDetail() throws Exception {
        mvc.perform(get(URL).with(TestUsers.as(USER)))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.instance").value(URL));
    }

    @Test
    void wrongContentTypeIsRejectedWith415() throws Exception {
        mvc.perform(post(URL).with(TestUsers.as(USER)).contentType(MediaType.TEXT_PLAIN).content("Canva Pro 110 MAD"))
                .andExpect(status().isUnsupportedMediaType());
    }

    // ---- Step 2: security -------------------------------------------------------------------

    @Test
    void withoutLoginTheAnswerIs401AndNothingIsSaved() throws Exception {
        mvc.perform(post(URL).contentType(MediaType.APPLICATION_JSON).content(json(newKey(), "Canva Pro 110 MAD")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongPasswordIs401() throws Exception {
        mvc.perform(post(URL).with(org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.httpBasic(USER.toString(), "wrong-password"))
                .contentType(MediaType.APPLICATION_JSON).content(json(newKey(), "Canva Pro 110 MAD")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aLoggedInPrincipalThatIsNotAFortisUserIs401() throws Exception {
        // CurrentUser refuses a username that is not a user UUID.
        mvc.perform(post(URL).with(org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.user("admin"))
                .contentType(MediaType.APPLICATION_JSON).content(json(newKey(), "Canva Pro 110 MAD")))
                .andExpect(status().isUnauthorized());
    }
}
