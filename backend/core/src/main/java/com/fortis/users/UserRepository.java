package com.fortis.users;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The users table (V1). Only what the backend needs so far. ARCHITECTURE.md §5 "users/". */
@Repository
public class UserRepository {

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The user's IANA time zone (users.timezone, e.g. Africa/Casablanca). "Today" for reminders is
     * the user's local today, not the server's. Falls back to UTC if the stored value is unusable.
     */
    public ZoneId timeZone(UUID userId) {
        String zone = jdbc.sql("SELECT timezone FROM users WHERE id = :id AND deleted_at IS NULL")
                .param("id", userId)
                .query(String.class)
                .optional()
                .orElse("UTC");
        try {
            return ZoneId.of(zone);
        } catch (DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }
}
