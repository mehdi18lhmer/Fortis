package com.fortis.connections;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * GET /v1/connections: one email connection, without any secret or internal reference.
 *
 * @param account  the Gmail address it reads (the user's own account)
 * @param status   ACTIVE, ERROR (Google refused the access: reconnect), REVOKED
 * @param lastScan the latest scan, or null before the first one
 */
public record ConnectionView(UUID id, String provider, String account, String status, List<String> scopes,
        Instant createdAt, Instant lastSyncAt, Instant revokedAt, LastScan lastScan) {

    /** @param errorCode a safe code (TOKEN_REVOKED, GOOGLE_UNAVAILABLE, CONSENT_MISSING), never provider text */
    public record LastScan(String status, int messagesSeen, int receiptsFound, Instant startedAt, Instant completedAt,
            String errorCode) {
    }
}
