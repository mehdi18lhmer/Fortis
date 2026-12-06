package com.fortis.privacy;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Erases a user's account and everything Fortis holds about them (POST /v1/privacy/delete-request).
 *
 * How: deleting the users row removes every user-owned row, because every table that holds user
 * data references users(id) (directly or through its owner) with ON DELETE CASCADE — the integration
 * test checks that no table with a user_id column keeps a row. Queued background jobs are not linked
 * by a foreign key (outbox_events has no user_id), so the ones carrying this user's id are deleted
 * too: no worker will touch the user again.
 *
 * Nothing is kept: no tombstone, no identity reference. A later sign-in with the same account
 * starts a new, empty Fortis account. One thing Fortis cannot erase is reported to the user
 * (RETAINED): receipt text already sent to the AI provider is under that provider's own retention policy.
 */
@Service
public class PrivacyService {

    /** Codes the app turns into plain-language notes after the deletion. */
    public static final List<String> RETAINED = List.of("AI_PROVIDER_COPIES");

    public record Erasure(Instant erasedAt, List<String> retained) {
    }

    private final JdbcClient jdbc;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final com.fortis.connections.ConnectionService connections;

    public PrivacyService(JdbcClient jdbc, Clock clock, ApplicationEventPublisher events,
            com.fortis.connections.ConnectionService connections) {
        this.connections = connections;
        this.jdbc = jdbc;
        this.clock = clock;
        this.events = events;
    }

    /**
     * Erases everything for this user, in one transaction. Repeating it changes nothing. Connected
     * Gmail access is revoked at Google (best effort); Microsoft refresh tokens are removed locally
     * because Microsoft does not expose a user-token revocation endpoint for this delegated flow.
     */
    @Transactional
    public Erasure erase(UUID userId) {
        connections.revokeAllAtProvider(userId);
        jdbc.sql("DELETE FROM users WHERE id = :u").param("u", userId).update();
        jdbc.sql("DELETE FROM outbox_events WHERE payload ->> 'userId' = :u").param("u", userId.toString()).update();
        events.publishEvent(new AccountErased(userId));
        return new Erasure(clock.instant(), RETAINED);
    }
}
