package com.fortis.connections;

import java.net.URI;
import java.time.Clock;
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
import com.fortis.common.outbox.Outbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.consent.ConsentGate;

@Service
public class OutlookConnectionService {

    private static final Logger log = LoggerFactory.getLogger(OutlookConnectionService.class);
    private static final String CONSENT_SOURCE = ConnectionService.CONSENT_SOURCE;
    private static final String CONSENT_PURPOSE = ConnectionService.CONSENT_PURPOSE;

    enum Result { connected, denied, failed, admin_required }

    private final OutlookSettings settings;
    private final MicrosoftClient microsoft;
    private final TokenVault vault;
    private final ConnectionRepository connections;
    private final ConsentGate consents;
    private final Outbox outbox;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    public OutlookConnectionService(OutlookSettings settings, MicrosoftClient microsoft, TokenVault vault,
            ConnectionRepository connections, ConsentGate consents, Outbox outbox, JdbcClient jdbc,
            TransactionTemplate transaction, Clock clock) {
        this.settings = settings;
        this.microsoft = microsoft;
        this.vault = vault;
        this.connections = connections;
        this.consents = consents;
        this.outbox = outbox;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.clock = clock;
    }

    public boolean available() {
        return settings.ready() && vault.ready();
    }

    public URI start(UUID userId, String returnUri) {
        if (!available()) {
            throw new ConnectionExceptions.OutlookUnavailable();
        }
        if (!settings.isAllowedReturnUri(returnUri)) {
            throw new ConnectionExceptions.InvalidReturnUri();
        }
        consents.requireActiveForProvider(userId, CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.OUTLOOK);
        String state = randomToken();
        String verifier = randomToken();
        String nonce = randomToken();
        Instant now = clock.instant();
        connections.savePendingSignIn(ConnectionRepository.OUTLOOK, Sha256.hex(state), userId, verifier, nonce,
                returnUri, now.plus(ConnectionService.SIGN_IN_TTL), now);
        return microsoft.authorizationUrl(state, nonce, ConnectionService.challenge(verifier), settings.redirectUri());
    }

    public Optional<URI> callback(String state, String code, String error, String errorSubcode) {
        if (state == null || state.isBlank() || state.length() > 200) {
            return Optional.empty();
        }
        Optional<ConnectionRepository.PendingSignIn> pending = connections.takePendingSignIn(
                Sha256.hex(state), ConnectionRepository.OUTLOOK, clock.instant());
        if (pending.isEmpty()) {
            return Optional.empty();
        }
        ConnectionRepository.PendingSignIn signIn = pending.get();
        if (error != null) {
            return Optional.of(back(signIn, isAdminConsentRequired(error, errorSubcode)
                    ? Result.admin_required : Result.denied));
        }
        if (code == null || code.isBlank()) {
            return Optional.of(back(signIn, Result.failed));
        }
        try {
            return Optional.of(back(signIn, connect(signIn, code)));
        } catch (MicrosoftClient.MicrosoftException e) {
            log.warn("outlook connect for user {} failed with {}", signIn.userId(), e.code());
            return Optional.of(back(signIn, "MAIL_READ_NOT_GRANTED".equals(e.code()) ? Result.denied : Result.failed));
        } catch (RuntimeException e) {
            log.warn("outlook connect for user {} failed with {}", signIn.userId(), e.getClass().getName());
            return Optional.of(back(signIn, Result.failed));
        }
    }

    private Result connect(ConnectionRepository.PendingSignIn signIn, String code) {
        MicrosoftClient.Tokens tokens = microsoft.exchangeCode(code, signIn.codeVerifier(), signIn.nonce(), settings.redirectUri());
        if (tokens.refreshToken() == null || tokens.identity() == null
                || !consents.isActiveForProvider(signIn.userId(), CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.OUTLOOK)) {
            return Result.denied;
        }
        UUID connectionId = transaction.execute(tx -> {
            Optional<ConnectionRepository.Stored> sameAccount = connections.findByProviderAccount(
                    signIn.userId(), ConnectionRepository.OUTLOOK, tokens.identity().accountId());
            List<ConnectionRepository.Stored> oldConnections = connections.liveForUpdate(
                    signIn.userId(), ConnectionRepository.OUTLOOK);
            List<String> oldRefs = new ArrayList<>();
            for (ConnectionRepository.Stored old : oldConnections) {
                if (old.tokenRef() != null) {
                    oldRefs.add(old.tokenRef());
                }
                if (sameAccount.isEmpty() || !sameAccount.get().id().equals(old.id())) {
                    connections.markRevoked(signIn.userId(), old.id(), clock.instant());
                }
            }
            oldRefs.forEach(ref -> vault.delete(signIn.userId(), ref));
            String ref = vault.store(signIn.userId(), tokens.refreshToken());
            UUID id;
            if (sameAccount.isPresent()) {
                id = sameAccount.get().id();
                connections.activate(signIn.userId(), id, tokens.identity().accountId(),
                        tokens.identity().accountLabel(), List.of(MicrosoftClient.MAIL_READ), ref);
            } else {
                id = connections.insertActive(signIn.userId(), ConnectionRepository.OUTLOOK,
                        tokens.identity().accountId(), tokens.identity().accountLabel(),
                        List.of(MicrosoftClient.MAIL_READ), ref, clock.instant());
            }
            return id;
        });
        log.info("outlook connected user={} connection={}", signIn.userId(), connectionId);
        return Result.connected;
    }

    public UUID requestScan(UUID userId) {
        if (!available()) {
            throw new ConnectionExceptions.OutlookUnavailable();
        }
        consents.requireActiveForProvider(userId, CONSENT_SOURCE, CONSENT_PURPOSE, ConnectionRepository.OUTLOOK);
        return transaction.execute(tx -> {
            ConnectionRepository.Stored live = connections.liveForUpdate(userId, ConnectionRepository.OUTLOOK)
                    .stream().filter(c -> "ACTIVE".equals(c.status()))
                    .findFirst().orElseThrow(ConnectionExceptions.ConnectionNotFound::new);
            queueScan(userId, live.id());
            return live.id();
        });
    }

    public void disconnect(UUID userId, UUID connectionId) {
        ConnectionRepository.Stored stored = connections.find(userId, connectionId)
                .filter(c -> ConnectionRepository.OUTLOOK.equals(c.provider()))
                .orElseThrow(ConnectionExceptions.ConnectionNotFound::new);
        if (!stored.live()) {
            return;
        }
        transaction.executeWithoutResult(tx -> {
            if (stored.tokenRef() != null) {
                vault.delete(userId, stored.tokenRef());
            }
            connections.markRevoked(userId, connectionId, clock.instant());
        });
    }

    record ScanAccess(String accessToken, String tokenRef) {}

    ScanAccess accessToken(UUID userId, ConnectionRepository.Stored connection, String refreshToken) {
        MicrosoftClient.Tokens tokens = microsoft.refresh(refreshToken);
        String tokenRef = connection.tokenRef();
        if (tokens.refreshToken() != null && !tokens.refreshToken().equals(refreshToken)) {
            tokenRef = transaction.execute(tx -> {
                String newRef = vault.store(userId, tokens.refreshToken());
                if (!connections.replaceTokenRef(userId, connection.id(), connection.tokenRef(), newRef)) {
                    throw new MicrosoftClient.MicrosoftException("OUTLOOK_UNAVAILABLE", null);
                }
                vault.delete(userId, connection.tokenRef());
                return newRef;
            });
        }
        return new ScanAccess(tokens.accessToken(), tokenRef);
    }

    public boolean scanPending(UUID userId) {
        return connections.findLive(userId, ConnectionRepository.OUTLOOK)
                .filter(connection -> scanPendingForConnection(connection.id())).isPresent();
    }

    private boolean scanPendingForConnection(UUID connectionId) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM outbox_events WHERE event_type = :t AND processed_at IS NULL
                                          AND payload ->> 'connectionId' = :c)""")
                .param("t", OutboxEvent.EventTypes.OUTLOOK_SCAN_REQUESTED).param("c", connectionId.toString())
                .query(Boolean.class).single();
    }

    private void queueScan(UUID userId, UUID connectionId) {
        if (!scanPendingForConnection(connectionId)) {
            outbox.add(new OutboxEvent.New("outlook-scan:" + connectionId + ":" + UUID.randomUUID(),
                    OutboxEvent.EventTypes.OUTLOOK_SCAN_REQUESTED, connectionId,
                    Map.of("userId", userId.toString(), "connectionId", connectionId.toString(), "trigger", "MANUAL")));
        }
    }

    private static URI back(ConnectionRepository.PendingSignIn signIn, Result result) {
        return UriComponentsBuilder.fromUriString(signIn.returnUri()).queryParam("outlook", result.name()).build().toUri();
    }

    private String randomToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean isAdminConsentRequired(String error, String subcode) {
        return "admin_consent_required".equalsIgnoreCase(error)
                || "admin_consent_required".equalsIgnoreCase(subcode)
                || "AADSTS65001".equalsIgnoreCase(subcode);
    }
}
