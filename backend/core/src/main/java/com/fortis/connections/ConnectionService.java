package com.fortis.connections;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import com.fortis.common.Sha256;
import com.fortis.orchestration.Workflow;
import com.fortis.orchestration.Workflows;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.consent.ConsentGate;

/**
 * Connecting Gmail (ARCHITECTURE.md §3.1 steps 1-2, §11.1), as a workflow the backend owns:
 *
 *   start     the logged-in user has the EMAIL_RECEIPT + DISCOVERY consent -> a single-use state and a
 *             PKCE verifier are saved -> the app opens Google's consent page (read-only Gmail).
 *   callback  Google sends the browser back with a code -> the state is taken (once, unexpired) -> the
 *             code is exchanged (with the verifier) -> read-only scope and the consent are checked
 *             again -> the refresh token goes to the TokenVault, the connection keeps its reference ->
 *             a first scan is queued -> the browser goes back to the app (an allowlisted deep link).
 *   disconnect the grant is revoked at Google (best effort), the secret deleted, the row kept as REVOKED.
 *   scan      queues a scan (GmailScanWorker); one pending scan per connection at most.
 *
 * Tokens never reach the app, the logs or an exception message.
 */
@Service
public class ConnectionService {

    private static final Logger log = LoggerFactory.getLogger(ConnectionService.class);

    public static final String CONSENT_SOURCE = "EMAIL_RECEIPT";
    public static final String CONSENT_PURPOSE = "DISCOVERY";
    static final Duration SIGN_IN_TTL = Duration.ofMinutes(10);

    /** Where the browser goes after the callback: ?gmail=<result>. */
    public enum Result { connected, denied, failed }

    private final GmailSettings settings;
    private final GoogleClient google;
    private final TokenVault vault;
    private final ConnectionRepository connections;
    private final ConsentGate consents;
    private final Workflows workflows;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public ConnectionService(GmailSettings settings, GoogleClient google, TokenVault vault, ConnectionRepository connections,
            ConsentGate consents, Workflows workflows, JdbcClient jdbc, TransactionTemplate transaction, Clock clock) {
        this.settings = settings;
        this.google = google;
        this.vault = vault;
        this.connections = connections;
        this.consents = consents;
        this.workflows = workflows;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
    }

    public boolean available() {
        return settings.ready() && vault.ready();
    }

    /**
     * @return Google's consent page to open in the browser
     * @throws ConnectionExceptions.GmailUnavailable   switched off or not configured
     * @throws ConnectionExceptions.InvalidReturnUri   not one of the app's own links
     * @throws com.fortis.consent.ConsentRequiredException no active Gmail consent (403)
     */
    public URI start(UUID userId, String returnUri) {
        if (!available()) {
            throw new ConnectionExceptions.GmailUnavailable();
        }
        if (!settings.isAllowedReturnUri(returnUri)) {
            throw new ConnectionExceptions.InvalidReturnUri();
        }
        consents.requireActiveForProvider(userId, CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.GMAIL);
        String state = randomToken();
        String verifier = randomToken();
        Instant now = clock.instant();
        connections.savePendingSignIn(ConnectionRepository.GMAIL, Sha256.hex(state), userId, verifier, null,
                returnUri, now.plus(SIGN_IN_TTL), now);
        return google.authorizationUrl(state, challenge(verifier));
    }

    /**
     * Google's redirect. @return the app link to send the browser to, or empty when the state is
     * unknown/expired/used (the caller shows a plain "go back to Fortis" page: we do not know the app).
     */
    public Optional<URI> callback(String state, String code, String error) {
        if (state == null || state.isBlank() || state.length() > 200) {
            return Optional.empty();
        }
        Optional<ConnectionRepository.PendingSignIn> pending = connections.takePendingSignIn(
                Sha256.hex(state), ConnectionRepository.GMAIL, clock.instant());
        if (pending.isEmpty()) {
            return Optional.empty();
        }
        ConnectionRepository.PendingSignIn signIn = pending.get();
        if (error != null || code == null || code.isBlank()) {
            return Optional.of(back(signIn, Result.denied)); // the user pressed Cancel at Google
        }
        try {
            return Optional.of(back(signIn, connect(signIn.userId(), code, signIn.codeVerifier())));
        } catch (RuntimeException e) {
            log.warn("gmail connect for user {} failed with {}", signIn.userId(),
                    e instanceof GoogleClient.GoogleException g ? g.code() : e.getClass().getName());
            return Optional.of(back(signIn, Result.failed));
        }
    }

    private Result connect(UUID userId, String code, String verifier) {
        GoogleClient.Tokens tokens = google.exchangeCode(code, verifier);
        boolean readOnlyGranted = tokens.scopes().contains(GmailSettings.SCOPE);
        if (!readOnlyGranted || tokens.refreshToken() == null
                || !consents.isActiveForProvider(userId, CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.GMAIL)) {
            // The user unticked Gmail on Google's page, or revoked the consent meanwhile: keep nothing.
            google.revoke(tokens.refreshToken() != null ? tokens.refreshToken() : tokens.accessToken());
            return Result.denied;
        }
        String account = google.emailAddress(tokens.accessToken()).orElse(null);
        List<String> oldTokens = new ArrayList<>();
        UUID connectionId = transaction.execute(tx -> {
            Instant now = clock.instant();
            // Reconnecting replaces the old connection: one live Gmail connection per user.
            for (ConnectionRepository.Stored old : connections.liveForUpdate(userId, ConnectionRepository.GMAIL)) {
                vault.read(userId, old.tokenRef()).ifPresent(oldTokens::add);
                vault.delete(userId, old.tokenRef());
                connections.markRevoked(userId, old.id(), now);
            }
            String ref = vault.store(userId, tokens.refreshToken());
            UUID id = connections.insertActive(userId, ConnectionRepository.GMAIL, account, account,
                    List.of(GmailSettings.SCOPE), ref, now);
            queueScan(userId, id, "INITIAL");
            return id;
        });
        oldTokens.forEach(google::revoke); // after commit: a failure here must not undo the new connection
        log.info("gmail connected user={} connection={}", userId, connectionId);
        return Result.connected;
    }

    public List<ConnectionView> list(UUID userId) {
        return connections.list(userId);
    }

    /** Disconnects: revoked at Google (best effort), the secret deleted, the row kept as history. */
    public void disconnect(UUID userId, UUID connectionId) {
        ConnectionRepository.Stored stored = connections.find(userId, connectionId)
                .orElseThrow(ConnectionExceptions.ConnectionNotFound::new);
        if (!stored.live()) {
            return; // already disconnected
        }
        Optional<String> token = vault.read(userId, stored.tokenRef());
        transaction.executeWithoutResult(tx -> {
            vault.delete(userId, stored.tokenRef());
            connections.markRevoked(userId, connectionId, clock.instant());
        });
        token.ifPresent(google::revoke);
    }

    /** Revokes every live connection of the user at Google (best effort), e.g. before erasing the account. */
    public void revokeAllAtProvider(UUID userId) {
        jdbc.sql("""
                        SELECT encrypted_token_ref FROM connections
                         WHERE user_id = :u AND provider = 'GMAIL' AND revoked_at IS NULL
                           AND encrypted_token_ref IS NOT NULL
                        """)
                .param("u", userId).query(String.class).list()
                .forEach(ref -> vault.read(userId, ref).ifPresent(google::revoke));
    }

    /**
     * Queues a scan of the user's live Gmail connection (POST /v1/connections/email/scan).
     * @return the connection id
     */
    public UUID requestScan(UUID userId) {
        if (!available()) {
            throw new ConnectionExceptions.GmailUnavailable();
        }
        consents.requireActiveForProvider(userId, CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.GMAIL);
        ConnectionRepository.Stored live = connections.findLive(userId, ConnectionRepository.GMAIL)
                .filter(c -> "ACTIVE".equals(c.status()))
                .orElseThrow(ConnectionExceptions.ConnectionNotFound::new);
        transaction.executeWithoutResult(tx -> queueScan(userId, live.id(), "MANUAL"));
        return live.id();
    }

    private void queueScan(UUID userId, UUID connectionId, String trigger) {
        boolean pending = jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM outbox_events WHERE event_type = :t AND processed_at IS NULL
                                          AND payload ->> 'connectionId' = :c)""")
                .param("t", OutboxEvent.EventTypes.GMAIL_SCAN_REQUESTED).param("c", connectionId.toString())
                .query(Boolean.class).single();
        if (!pending) {
            workflows.start(Workflow.GMAIL_SCAN, userId, connectionId, trigger, new OutboxEvent.New("gmail-scan:" + connectionId + ":" + UUID.randomUUID(),
                    OutboxEvent.EventTypes.GMAIL_SCAN_REQUESTED, connectionId,
                    Map.of("userId", userId.toString(), "connectionId", connectionId.toString(), "trigger", trigger)));
        }
    }

    private static URI back(ConnectionRepository.PendingSignIn signIn, Result result) {
        return UriComponentsBuilder.fromUriString(signIn.returnUri()).queryParam("gmail", result.name()).build().toUri();
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** PKCE S256: base64url(SHA-256(verifier)). */
    static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
