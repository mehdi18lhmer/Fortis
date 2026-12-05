package com.fortis.connections;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The only code that talks to Google for Gmail: OAuth (authorize URL, code exchange, refresh, revoke)
 * and the read-only Gmail API calls a scan needs. Tokens are passed in and out, never logged; a Google
 * error becomes a code (GoogleException.code), never the provider's error body.
 */
@Component
public class GoogleClient {

    static final String AUTHORIZE = "https://accounts.google.com/o/oauth2/v2/auth";
    static final String TOKEN = "https://oauth2.googleapis.com/token";
    static final String REVOKE = "https://oauth2.googleapis.com/revoke";
    static final String GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me";

    /** Tokens from the code exchange. refreshToken is null if Google did not send one. */
    public record Tokens(String accessToken, String refreshToken, List<String> scopes) {
    }

    /** One Gmail message: its id, when Gmail received it (epoch ms), and its payload (headers + parts). */
    public record Message(String id, long internalDateMillis, JsonNode payload) {
    }

    /** A Google call failed. code: TOKEN_REVOKED (the user must reconnect) or GOOGLE_UNAVAILABLE (retry). */
    public static class GoogleException extends RuntimeException {
        private final String code;

        GoogleException(String code) {
            super("Google call failed: " + code);
            this.code = code;
        }

        public String code() {
            return code;
        }

        public boolean revoked() {
            return "TOKEN_REVOKED".equals(code);
        }
    }

    @Configuration
    static class Http {
        @Bean
        RestTemplate googleHttp() {
            var requests = new SimpleClientHttpRequestFactory();
            requests.setConnectTimeout(Duration.ofSeconds(5));
            requests.setReadTimeout(Duration.ofSeconds(15));
            return new RestTemplate(requests);
        }
    }

    private final RestTemplate http;
    private final JsonMapper json;
    private final GmailSettings settings;

    public GoogleClient(@Qualifier("googleHttp") RestTemplate http, JsonMapper json, GmailSettings settings) {
        this.http = http;
        this.json = json;
        this.settings = settings;
    }

    /** The Google consent page for read-only Gmail, with state and PKCE (S256). */
    public URI authorizationUrl(String state, String codeChallenge) {
        return UriComponentsBuilder.fromUriString(AUTHORIZE)
                .queryParam("client_id", settings.clientId())
                .queryParam("redirect_uri", settings.redirectUri().toString())
                .queryParam("response_type", "code")
                .queryParam("scope", GmailSettings.SCOPE)
                .queryParam("access_type", "offline") // a refresh token, so scans work later
                .queryParam("prompt", "consent")      // Google sends the refresh token again on reconnect
                .queryParam("include_granted_scopes", "false")
                .queryParam("state", state)
                .queryParam("code_challenge", codeChallenge)
                .queryParam("code_challenge_method", "S256")
                .encode().build().toUri();
    }

    public Tokens exchangeCode(String code, String codeVerifier) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("code_verifier", codeVerifier);
        form.add("redirect_uri", settings.redirectUri().toString());
        JsonNode body = postForm(TOKEN, form);
        String scope = text(body, "scope").orElse("");
        return new Tokens(text(body, "access_token").orElseThrow(() -> new GoogleException("GOOGLE_UNAVAILABLE")),
                text(body, "refresh_token").orElse(null),
                List.of(scope.split(" ")));
    }

    /** A fresh access token (kept in memory only). TOKEN_REVOKED when the user removed the access. */
    public String accessToken(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);
        return text(postForm(TOKEN, form), "access_token").orElseThrow(() -> new GoogleException("GOOGLE_UNAVAILABLE"));
    }

    /** Best effort: tells Google to drop the grant. False when Google could not be reached. */
    public boolean revoke(String token) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", token);
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            http.postForEntity(REVOKE, new HttpEntity<>(form, headers), String.class);
            return true;
        } catch (HttpClientErrorException e) {
            return true; // 400 = already invalid: nothing left to revoke
        } catch (RestClientException e) {
            return false;
        }
    }

    /** The Gmail address of the account (shown as "Connected as …"). */
    public Optional<String> emailAddress(String accessToken) {
        return text(get(URI.create(GMAIL + "/profile"), accessToken), "emailAddress");
    }

    /** Ids of the messages matching a Gmail search, newest first, at most `max`. */
    public List<String> searchMessageIds(String accessToken, String query, int max) {
        URI uri = UriComponentsBuilder.fromUriString(GMAIL + "/messages")
                .queryParam("q", query).queryParam("maxResults", max)
                .encode().build().toUri();
        List<String> ids = new ArrayList<>();
        JsonNode messages = get(uri, accessToken).path("messages");
        for (JsonNode m : messages) {
            text(m, "id").ifPresent(ids::add);
        }
        return ids.size() > max ? ids.subList(0, max) : ids;
    }

    public Message message(String accessToken, String id) {
        URI uri = UriComponentsBuilder.fromUriString(GMAIL + "/messages/{id}").queryParam("format", "full")
                .buildAndExpand(id).encode().toUri();
        JsonNode body = get(uri, accessToken);
        long internalDate = text(body, "internalDate").map(Long::parseLong).orElse(0L);
        return new Message(id, internalDate, body.path("payload"));
    }

    private JsonNode get(URI uri, String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        try {
            return json.readTree(http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody());
        } catch (HttpClientErrorException.Unauthorized | HttpClientErrorException.Forbidden e) {
            throw new GoogleException("TOKEN_REVOKED");
        } catch (RestClientException | IllegalArgumentException e) {
            throw new GoogleException("GOOGLE_UNAVAILABLE");
        } catch (RuntimeException e) {
            throw new GoogleException("GOOGLE_UNAVAILABLE"); // unreadable JSON
        }
    }

    private JsonNode postForm(String url, MultiValueMap<String, String> form) {
        form.add("client_id", settings.clientId());
        form.add("client_secret", settings.clientSecret());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        try {
            return json.readTree(http.postForEntity(url, new HttpEntity<>(form, headers), String.class).getBody());
        } catch (HttpClientErrorException e) {
            // invalid_grant: the refresh token was revoked/expired, or the code was already used.
            throw new GoogleException(e.getResponseBodyAsString().contains("invalid_grant") ? "TOKEN_REVOKED" : "GOOGLE_UNAVAILABLE");
        } catch (RestClientException e) {
            throw new GoogleException("GOOGLE_UNAVAILABLE");
        } catch (RuntimeException e) {
            throw new GoogleException("GOOGLE_UNAVAILABLE");
        }
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? Optional.empty() : Optional.of(value.asText());
    }
}
