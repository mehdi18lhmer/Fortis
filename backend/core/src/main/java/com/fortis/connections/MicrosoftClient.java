package com.fortis.connections;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fortis.common.Sha256;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Microsoft OAuth and Graph calls. Provider errors are converted to safe codes and never logged. */
@Component
public class MicrosoftClient {

    static final String AUTHORIZE = "https://login.microsoftonline.com/common/oauth2/v2.0/authorize";
    static final String TOKEN = "https://login.microsoftonline.com/common/oauth2/v2.0/token";
    static final String GRAPH = "https://graph.microsoft.com/v1.0";
    static final String MAIL_READ = "https://graph.microsoft.com/Mail.Read";
    static final String JWKS = "https://login.microsoftonline.com/common/discovery/v2.0/keys";
    static final String REQUESTED_SCOPES = "openid profile email offline_access " + MAIL_READ;

    public record Identity(String accountId, String accountLabel) {
    }

    public record Tokens(String accessToken, String refreshToken, List<String> scopes, Identity identity) {
    }

    public record MessageSummary(String id, Instant receivedAt) {
    }

    public record Message(String id, Instant receivedAt, String text) {
    }

    public static class MicrosoftException extends RuntimeException {
        private final String code;
        private final Duration retryAfter;

        MicrosoftException(String code, Duration retryAfter) {
            super(code);
            this.code = code;
            this.retryAfter = retryAfter;
        }

        public String code() {
            return code;
        }

        public Duration retryAfter() {
            return retryAfter;
        }

        public boolean revoked() {
            return "TOKEN_REVOKED".equals(code);
        }
    }

    @Configuration
    static class Http {
        @Bean("outlookHttp")
        RestTemplate outlookHttp() {
            var requests = new SimpleClientHttpRequestFactory();
            requests.setConnectTimeout(Duration.ofSeconds(5));
            requests.setReadTimeout(Duration.ofSeconds(15));
            return new RestTemplate(requests);
        }

        @Bean("microsoftIdTokenDecoder")
        JwtDecoder microsoftIdTokenDecoder(OutlookSettings settings, @Qualifier("outlookHttp") RestTemplate http) {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(JWKS)
                    .jwsAlgorithm(SignatureAlgorithm.RS256).restOperations(http).build();
            OAuth2TokenValidator<Jwt> issuerAndAudience = jwt -> {
                String tenantId = jwt.getClaimAsString("tid");
                String issuer = jwt.getIssuer() == null ? null : jwt.getIssuer().toString();
                boolean tenantValid = false;
                try {
                    tenantValid = tenantId != null
                            && issuer != null
                            && issuer.equals("https://login.microsoftonline.com/" + UUID.fromString(tenantId) + "/v2.0");
                } catch (IllegalArgumentException ignored) {
                    // Invalid tenant identifiers are rejected below.
                }
                if (!tenantValid || !jwt.getAudience().contains(settings.clientId())) {
                    return OAuth2TokenValidatorResult.failure(
                            new OAuth2Error("invalid_token", "Invalid Microsoft ID token", null));
                }
                return OAuth2TokenValidatorResult.success();
            };
            decoder.setJwtValidator(new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefault(), issuerAndAudience));
            return decoder;
        }
    }

    private final RestTemplate http;
    private final JsonMapper json;
    private final OutlookSettings settings;
    private final JwtDecoder idTokenDecoder;
    private final Clock clock;

    public MicrosoftClient(@Qualifier("outlookHttp") RestTemplate http, JsonMapper json, OutlookSettings settings,
            @Qualifier("microsoftIdTokenDecoder") JwtDecoder idTokenDecoder, Clock clock) {
        this.http = http;
        this.json = json;
        this.settings = settings;
        this.clock = clock;
        this.idTokenDecoder = idTokenDecoder;
    }

    public URI authorizationUrl(String state, String nonce, String codeChallenge, URI redirectUri) {
        return UriComponentsBuilder.fromUriString(AUTHORIZE)
                .queryParam("client_id", settings.clientId())
                .queryParam("response_type", "code")
                .queryParam("response_mode", "query")
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", REQUESTED_SCOPES)
                .queryParam("state", state)
                .queryParam("nonce", nonce)
                .queryParam("code_challenge", codeChallenge)
                .queryParam("code_challenge_method", "S256")
                .encode().build().toUri();
    }

    public Tokens exchangeCode(String code, String verifier, String nonce, URI redirectUri) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", code);
        form.add("code_verifier", verifier);
        form.add("redirect_uri", redirectUri.toString());
        form.add("scope", REQUESTED_SCOPES);
        return tokens(postForm(TOKEN, form), nonce, false);
    }

    public Tokens refresh(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", refreshToken);
        form.add("scope", REQUESTED_SCOPES);
        return tokens(postForm(TOKEN, form), null, true);
    }

    public List<MessageSummary> searchInbox(String accessToken, String term, int max) {
        URI uri = UriComponentsBuilder.fromUriString(GRAPH + "/me/mailFolders/inbox/messages")
                .queryParam("$search", "\"" + term + "\"")
                .queryParam("$top", max)
                .queryParam("$select", "id,receivedDateTime")
                .encode().build().toUri();
        JsonNode values = get(uri, accessToken, "IdType=\"ImmutableId\"").path("value");
        List<MessageSummary> results = new ArrayList<>();
        for (JsonNode value : values) {
            String id = text(value, "id").orElse(null);
            Instant received = text(value, "receivedDateTime").flatMap(MicrosoftClient::instant).orElse(null);
            if (id != null && received != null) {
                results.add(new MessageSummary(id, received));
            }
        }
        return results;
    }

    public Message message(String accessToken, MessageSummary summary) {
        URI uri = UriComponentsBuilder.fromUriString(GRAPH + "/me/messages/{id}")
                .queryParam("$select", "id,subject,from,receivedDateTime,body")
                .encode().buildAndExpand(summary.id()).toUri();
        JsonNode body = get(uri, accessToken, "IdType=\"ImmutableId\", outlook.body-content-type=\"text\"");
        String subject = text(body, "subject").orElse("");
        String from = body.path("from").path("emailAddress").path("name").asText("");
        String content = body.path("body").path("content").asText("");
        String contentType = body.path("body").path("contentType").asText("");
        if ("html".equalsIgnoreCase(contentType)) {
            content = GmailMessageText.htmlToText(content);
        }
        String text = ("From: " + safeHeader(from) + "\nSubject: " + safeHeader(subject) + "\n\n" + content).strip();
        if (text.length() > GmailMessageText.MAX_CHARS) {
            text = text.substring(0, GmailMessageText.MAX_CHARS);
        }
        Instant received = text(body, "receivedDateTime").flatMap(MicrosoftClient::instant).orElse(summary.receivedAt());
        return new Message(summary.id(), received, text);
    }

    private Tokens tokens(JsonNode body, String nonce, boolean refreshing) {
        String access = text(body, "access_token").orElseThrow(() -> new MicrosoftException("OUTLOOK_UNAVAILABLE", null));
        String type = text(body, "token_type").orElse("");
        if (!"bearer".equalsIgnoreCase(type)) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
        String scope = text(body, "scope").orElse("");
        List<String> scopes = scope.isBlank() && refreshing ? List.of("Mail.Read") : List.of(scope.split("\\s+"));
        if (!scopes.contains("Mail.Read") && !scopes.contains(MAIL_READ)) {
            throw new MicrosoftException("MAIL_READ_NOT_GRANTED", null);
        }
        String idToken = text(body, "id_token").orElse(null);
        Identity identity = nonce == null ? null : identity(idToken, nonce);
        return new Tokens(access, text(body, "refresh_token").orElse(null), scopes, identity);
    }

    private Identity identity(String token, String expectedNonce) {
        if (token == null) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
        try {
            Jwt jwt = idTokenDecoder.decode(token);
            if (!expectedNonce.equals(jwt.getClaimAsString("nonce"))) {
                throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
            }
            String subject = jwt.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
            }
            String label = firstText(jwt.getClaimAsString("email"), jwt.getClaimAsString("preferred_username"));
            if (label != null && label.length() > 320) {
                label = null;
            }
            return new Identity(Sha256.hex("outlook:" + settings.clientId() + ":" + subject), label);
        } catch (JwtException e) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
    }

    private JsonNode postForm(String endpoint, MultiValueMap<String, String> form) {
        form.add("client_id", settings.clientId());
        form.add("client_secret", settings.clientSecret());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        try {
            ResponseEntity<String> response = http.postForEntity(endpoint, new HttpEntity<>(form, headers), String.class);
            return parse(response.getBody());
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 400 && "invalid_grant".equals(errorCode(e.getResponseBodyAsString()))) {
                throw new MicrosoftException("TOKEN_REVOKED", null);
            }
            throw providerFailure(e);
        } catch (RestClientException e) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
    }

    private JsonNode get(URI uri, String accessToken, String prefer) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        headers.set("Prefer", prefer);
        try {
            return parse(http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody());
        } catch (HttpStatusCodeException e) {
            if (e.getStatusCode().value() == 401 || e.getStatusCode().value() == 403) {
                throw new MicrosoftException("TOKEN_REVOKED", null);
            }
            throw providerFailure(e);
        } catch (RestClientException e) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
        try {
            return json.readTree(body);
        } catch (RuntimeException e) {
            throw new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
        }
    }

    private MicrosoftException providerFailure(HttpStatusCodeException e) {
        if (e.getStatusCode().value() == 429) {
            return new MicrosoftException("OUTLOOK_THROTTLED", retryAfter(e));
        }
        return new MicrosoftException("OUTLOOK_UNAVAILABLE", null);
    }

    private Duration retryAfter(HttpStatusCodeException e) {
        String value = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (value == null) {
            return null;
        }
        try {
            return Duration.ofSeconds(Math.max(1, Math.min(3600, Long.parseLong(value))));
        } catch (NumberFormatException ignored) {
            try {
                Duration delay = Duration.between(clock.instant(),
                        ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
                return Duration.ofSeconds(Math.max(1, Math.min(3600, delay.getSeconds())));
            } catch (RuntimeException ignoredAgain) {
                return null;
            }
        }
    }

    private String errorCode(String body) {
        try {
            return text(json.readTree(body), "error").orElse("");
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static Optional<Instant> instant(String value) {
        try {
            return Optional.of(Instant.parse(value));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() || value.asText().isBlank() ? Optional.empty() : Optional.of(value.asText());
    }

    private static String safeHeader(String value) {
        return value == null ? "" : value.replace('\r', ' ').replace('\n', ' ').strip();
    }

    private static String firstText(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.strip();
        }
        return second == null || second.isBlank() ? null : second.strip();
    }
}
