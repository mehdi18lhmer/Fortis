package com.fortis.connections;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ForwardingAddressRepository {

    private final JdbcClient jdbc;

    public ForwardingAddressRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Address(UUID id, UUID userId, String alias, Instant createdAt, Instant revokedAt) {
    }

    public Optional<Address> active(UUID userId) {
        return jdbc.sql("""
                        SELECT id, user_id, alias, created_at, revoked_at
                          FROM receipt_forwarding_addresses
                         WHERE user_id = :userId AND revoked_at IS NULL
                        """)
                .param("userId", userId)
                .query(this::map)
                .optional();
    }

    public Optional<UUID> userForAlias(String alias) {
        return jdbc.sql("""
                        SELECT user_id FROM receipt_forwarding_addresses
                         WHERE alias = :alias AND revoked_at IS NULL
                        """)
                .param("alias", alias)
                .query(UUID.class)
                .optional();
    }

    public Address createIfAbsent(UUID userId, String alias, Instant now) {
        jdbc.sql("""
                        INSERT INTO receipt_forwarding_addresses (user_id, alias, created_at)
                        VALUES (:userId, :alias, :now)
                        ON CONFLICT (user_id) WHERE revoked_at IS NULL DO NOTHING
                        """)
                .param("userId", userId)
                .param("alias", alias)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .update();
        return active(userId).orElseThrow(() -> new IllegalStateException("Forwarding address insert failed"));
    }

    public void revokeActive(UUID userId, Instant now) {
        jdbc.sql("""
                        UPDATE receipt_forwarding_addresses SET revoked_at = :now
                         WHERE user_id = :userId AND revoked_at IS NULL
                        """)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("userId", userId)
                .update();
    }

    private Address map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        OffsetDateTime revokedAt = rs.getObject("revoked_at", OffsetDateTime.class);
        return new Address(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("alias"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                revokedAt == null ? null : revokedAt.toInstant());
    }
}
