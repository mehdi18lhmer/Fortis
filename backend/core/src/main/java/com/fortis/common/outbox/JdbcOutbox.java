package com.fortis.common.outbox;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * PostgreSQL implementation of the outbox (table outbox_events).
 *
 * JdbcClient is Spring's small, modern way to run SQL: you write the SQL yourself, give named
 * parameters (:name), and map the rows. No hidden queries — what you read is what runs.
 */
@Repository
public class JdbcOutbox implements Outbox {

    public enum FailureResult {
        RETRIED,
        GAVE_UP,
        CLAIM_LOST
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;

    public JdbcOutbox(JdbcClient jdbc, JsonMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    @Override
    public void add(OutboxEvent.New event) {
        add(event, clock.instant());
    }

    private void add(OutboxEvent.New event, Instant availableAt) {
        UUID userId = event.userId();
        if (userId == null && isUserOwnedEvent(event.eventType())) {
            throw new IllegalArgumentException("User-owned outbox events require an explicit owner");
        }
        validatePayloadOwner(event.payload(), userId);
        // ON CONFLICT ... DO NOTHING: a second event with the same idempotency key is ignored.
        // CAST(... AS jsonb): we send the JSON as text and PostgreSQL turns it into JSONB.
        jdbc.sql("""
                        INSERT INTO outbox_events (idempotency_key, event_type, aggregate_id, payload, available_at, user_id)
                        VALUES (:key, :type, :aggregateId, CAST(:payload AS jsonb), :now, :userId)
                        ON CONFLICT (idempotency_key) DO NOTHING
                        """)
                .param("key", event.idempotencyKey())
                .param("type", event.eventType())
                .param("aggregateId", event.aggregateId())
                .param("payload", json.writeValueAsString(event.payload()))
                .param("now", availableAt.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .update();
    }

    private static boolean isUserOwnedEvent(String eventType) {
        return OutboxEvent.EventTypes.EVIDENCE_RECEIVED.equals(eventType)
                || OutboxEvent.EventTypes.ANALYSIS_REQUESTED.equals(eventType)
                || OutboxEvent.EventTypes.REMINDER_DUE.equals(eventType);
    }

    private static void validatePayloadOwner(Map<String, Object> payload, UUID ownerId) {
        for (String key : List.of("userId", "user_id")) {
            Object raw = payload.get(key);
            if (raw == null) continue;
            try {
                UUID payloadOwner = UUID.fromString(raw.toString());
                if (!payloadOwner.equals(ownerId)) {
                    throw new IllegalArgumentException("Outbox payload owner does not match explicit event owner");
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Outbox payload has an invalid or mismatched " + key, e);
            }
        }
    }

    /**
     * Like {@link #add}, but returns the event's id — the new one, or the existing one if an
     * event with this idempotency key was already there. Used when another row must point to the
     * event (reminders.outbox_event_id).
     */
    public UUID addReturningId(OutboxEvent.New event) {
        return addReturningId(event, clock.instant());
    }

    /** Adds a delayed event, e.g. a reminder that must not be claimed before its due time. */
    public UUID addReturningId(OutboxEvent.New event, Instant availableAt) {
        add(event, availableAt);
        return jdbc.sql("SELECT id FROM outbox_events WHERE idempotency_key = :key")
                .param("key", event.idempotencyKey())
                .query(UUID.class)
                .single();
    }

    /** Defers a newly-created event until its business due time. Called in its producer transaction. */
    public void deferUntil(UUID id, Instant dueAt) {
        jdbc.sql("UPDATE outbox_events SET available_at = :dueAt WHERE id = :id AND processed_at IS NULL")
                .param("dueAt", dueAt.atOffset(ZoneOffset.UTC)).param("id", id).update();
    }

    /** Deletes only terminal rows older than retention; SKIP LOCKED avoids active worker leases. */
    public int purgeProcessedBefore(OffsetDateTime cutoff, int limit) {
        return jdbc.sql("""
                        DELETE FROM outbox_events WHERE id IN (
                            SELECT id FROM outbox_events
                             WHERE processed_at IS NOT NULL AND processed_at < :cutoff
                             ORDER BY processed_at, id LIMIT :limit FOR UPDATE SKIP LOCKED
                        )
                        """)
                .param("cutoff", cutoff).param("limit", limit).update();
    }

    /**
     * Takes up to {@code limit} due events of one type for this worker, using a lease and a unique claim token.
     *
     * Why a lease and not "SELECT ... FOR UPDATE" kept open during the work?
     *   The work is an HTTP call that can take seconds. Holding a database transaction (and its
     *   row locks) open that long is bad. Instead we move available_at into the future by
     *   {@code lease}: other workers will not see the row until then. When the work finishes we
     *   mark it processed. If this worker crashes, the lease simply runs out and another worker
     *   retries the event. Nothing is lost.
     *
     * FOR UPDATE SKIP LOCKED: if two workers claim at the same time, each one skips the rows the
     * other is claiming, so the same event is never given to both.
     */
    public List<OutboxEvent> claimDue(String eventType, int limit, Duration lease) {
        OffsetDateTime now = utcNow();
        return jdbc.sql("""
                        UPDATE outbox_events
                           SET available_at = :leaseUntil, claim_token = gen_random_uuid()
                         WHERE id IN (
                               SELECT id FROM outbox_events
                                WHERE processed_at IS NULL
                                  AND event_type = :type
                                  AND available_at <= :now
                                ORDER BY available_at, created_at
                                LIMIT :limit
                                FOR UPDATE SKIP LOCKED)
                        RETURNING id, idempotency_key, event_type, aggregate_id, payload::text AS payload,
                                  payload_version, claim_token, retry_count
                        """)
                .param("leaseUntil", now.plus(lease))
                .param("type", eventType)
                .param("now", now)
                .param("limit", limit)
                .query(this::mapRow)
                .list();
    }

    /** The work succeeded: this event is done forever. */
    public boolean markProcessed(OutboxEvent event) {
        OffsetDateTime now = utcNow();
        return jdbc.sql("""
                        UPDATE outbox_events
                           SET processed_at = :now, error_status = NULL, claim_token = NULL
                         WHERE id = :id AND claim_token = :claimToken AND available_at > :now AND processed_at IS NULL
                        """)
                .param("now", now)
                .param("id", event.id())
                .param("claimToken", event.claimToken())
                .update() == 1;
    }

    /**
     * The work failed but may succeed later (Python down, timeout...): try again at {@code retryAt}.
     * errorStatus is a short CODE like "AI_UNAVAILABLE" — never an exception message, which could
     * contain personal data.
     */
    public boolean markFailed(OutboxEvent event, String errorStatus, Instant retryAt) {
        OffsetDateTime now = utcNow();
        return jdbc.sql("""
                        UPDATE outbox_events
                           SET retry_count = retry_count + 1, error_status = :error, available_at = :retryAt,
                               claim_token = NULL
                         WHERE id = :id AND claim_token = :claimToken AND available_at > :now AND processed_at IS NULL
                        """)
                .param("error", errorStatus)
                .param("retryAt", retryAt.atOffset(ZoneOffset.UTC))
                .param("id", event.id())
                .param("claimToken", event.claimToken())
                .param("now", now)
                .update() == 1;
    }

    /** Too many failures: stop retrying. The row stays (with its error code) for a human to look at. */
    public boolean giveUp(OutboxEvent event, String errorStatus) {
        OffsetDateTime now = utcNow();
        return jdbc.sql("""
                        UPDATE outbox_events
                           SET retry_count = retry_count + 1, error_status = :error, processed_at = :now,
                               claim_token = NULL
                         WHERE id = :id AND claim_token = :claimToken AND available_at > :now AND processed_at IS NULL
                        """)
                .param("error", errorStatus)
                .param("now", now)
                .param("id", event.id())
                .param("claimToken", event.claimToken())
                .update() == 1;
    }

    /**
     * Shared retry rule for workers: wait FIRST_BACKOFF, then twice as long each time
     * (30 s, 60 s, 120 s …), and give up after {@code maxAttempts} failures.
     *
     * @return the update outcome; {@link FailureResult#CLAIM_LOST} means another worker owns or completed the event
     */
    public FailureResult failWithBackoff(OutboxEvent event, String code, int maxAttempts, Duration firstBackoff) {
        int attempt = event.retryCount() + 1;
        if (attempt >= maxAttempts) {
            return giveUp(event, code) ? FailureResult.GAVE_UP : FailureResult.CLAIM_LOST;
        }
        return markFailed(event, code, clock.instant().plus(firstBackoff.multipliedBy(1L << (attempt - 1))))
                ? FailureResult.RETRIED
                : FailureResult.CLAIM_LOST;
    }

    /**
     * The work could not run yet because a shared budget is used up (the model provider's daily limit), not because it
     * failed: try again at {@code retryAt} WITHOUT counting an attempt. Retrying within minutes would only fail again,
     * and counting each wait as an attempt would give up on work that is fine. Bounded by age instead: an event older
     * than {@code giveUpAfter} is given up, so it can never wait forever.
     *
     * @return the update outcome; {@link FailureResult#CLAIM_LOST} means another worker owns or completed the event
     */
    public FailureResult postpone(OutboxEvent event, String code, Instant retryAt, Duration giveUpAfter) {
        OffsetDateTime now = utcNow();
        int updated = jdbc.sql("""
                        UPDATE outbox_events
                           SET error_status = :error, available_at = :retryAt, claim_token = NULL
                         WHERE id = :id AND claim_token = :claimToken AND available_at > :now
                           AND processed_at IS NULL AND created_at > :oldest
                        """)
                .param("error", code)
                .param("retryAt", retryAt.atOffset(ZoneOffset.UTC))
                .param("oldest", clock.instant().minus(giveUpAfter).atOffset(ZoneOffset.UTC))
                .param("id", event.id())
                .param("claimToken", event.claimToken())
                .param("now", now)
                .update();
        if (updated == 1) {
            return FailureResult.RETRIED;
        }
        return giveUp(event, code) ? FailureResult.GAVE_UP : FailureResult.CLAIM_LOST;
    }

    private OutboxEvent mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new OutboxEvent(
                rs.getObject("id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("event_type"),
                rs.getObject("aggregate_id", UUID.class),
                json.readValue(rs.getString("payload"), MAP),
                rs.getInt("payload_version"),
                rs.getObject("claim_token", UUID.class),
                rs.getInt("retry_count"));
    }

    private OffsetDateTime utcNow() {
        return OffsetDateTime.now(clock);
    }
}
