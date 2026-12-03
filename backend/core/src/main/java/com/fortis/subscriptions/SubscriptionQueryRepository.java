package com.fortis.subscriptions;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fortis.common.Money;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * STEP C — The READ side for subscriptions: one SQL query builds the whole card.
 *
 * "LEFT JOIN LATERAL (… LIMIT 1)" = "for each subscription, also fetch its newest X, or nothing".
 * Here: the newest FINANCIAL analysis result (monthly equivalent) and the next reminder. LEFT JOIN
 * keeps the subscription even when it has neither (then those columns are null = unknown).
 *
 * Every query is filtered by user_id: the owner check is part of the SQL, not an afterthought.
 */
@Repository
public class SubscriptionQueryRepository {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };

    private static final String CARD_SQL = """
            SELECT s.id, m.normalized_name AS merchant, s.plan, s.amount, s.currency, s.billing_cycle,
                   s.next_renewal, s.next_renewal_basis, s.state, s.last_verified_at,
                   (SELECT count(*) FROM evidence e WHERE e.user_id = s.user_id AND e.subscription_id = s.id) AS evidence_count,
                   fin.structured_result_json->>'monthly_equivalent_display' AS monthly_display,
                   fin.structured_result_json->>'currency' AS monthly_currency,
                   r.target_date AS reminder_target, r.lead_days AS reminder_lead, r.due_at AS reminder_due,
                   r.state AS reminder_state,
                   EXISTS (SELECT 1 FROM devices d WHERE d.user_id = s.user_id AND d.revoked_at IS NULL) AS has_device
              FROM subscriptions s
              JOIN merchants m ON m.id = s.merchant_id
              LEFT JOIN LATERAL (
                   SELECT ar.structured_result_json FROM analysis_results ar
                    WHERE ar.user_id = s.user_id AND ar.subscription_id = s.id AND ar.component = 'FINANCIAL'
                    ORDER BY ar.created_at DESC, ar.id DESC LIMIT 1) fin ON true
              LEFT JOIN LATERAL (
                   SELECT rm.target_date, rm.lead_days, rm.due_at, rm.state FROM reminders rm
                    WHERE rm.user_id = s.user_id AND rm.subscription_id = s.id
                      AND rm.state IN ('QUEUED', 'SENT') AND rm.target_date >= :today
                    ORDER BY rm.due_at, rm.id LIMIT 1) r ON true
             WHERE s.user_id = :userId
            """;

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public SubscriptionQueryRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The user's subscriptions: soonest renewal first, unknown renewal dates last. */
    public List<SubscriptionView> findAll(UUID userId, LocalDate today) {
        return jdbc.sql(CARD_SQL + " ORDER BY s.next_renewal NULLS LAST, s.created_at, s.id")
                .param("userId", userId)
                .param("today", today)
                .query(this::card)
                .list();
    }

    /** One of THIS user's subscriptions; another user's id gives empty (-> 404). */
    public Optional<SubscriptionView> findOne(UUID userId, UUID subscriptionId, LocalDate today) {
        return jdbc.sql(CARD_SQL + " AND s.id = :id")
                .param("userId", userId)
                .param("today", today)
                .param("id", subscriptionId)
                .query(this::card)
                .optional();
    }

    /** One evidence row as the app sees it: provenance + the quotes that support each field. */
    public record EvidenceView(UUID id, String sourceType, String eventType, String status,
            java.time.Instant capturedAt, String documentQuality, Map<String, String> supportingQuotes) {
    }

    /**
     * The evidence supporting a subscription. Never the raw receipt text: only the short quotes the
     * discovery check accepted (§11.1 "redacted supporting evidence refs").
     */
    public List<EvidenceView> evidence(UUID userId, UUID subscriptionId) {
        return jdbc.sql("""
                        SELECT e.id, e.source_type, e.event_type, e.status, e.captured_at, e.document_quality,
                               (SELECT dc.proposed_fields_json->'evidence_quotes' FROM discovery_candidates dc
                                 WHERE dc.user_id = e.user_id AND dc.evidence_id = e.id
                                   AND dc.review_status IN ('CONFIRMED', 'CORRECTED')
                                 LIMIT 1)::text AS quotes
                          FROM evidence e
                         WHERE e.user_id = :userId AND e.subscription_id = :subscriptionId
                         ORDER BY e.captured_at DESC, e.id
                        """)
                .param("userId", userId)
                .param("subscriptionId", subscriptionId)
                .query((rs, n) -> new EvidenceView(
                        rs.getObject("id", UUID.class),
                        rs.getString("source_type"),
                        rs.getString("event_type"),
                        rs.getString("status"),
                        rs.getObject("captured_at", OffsetDateTime.class).toInstant(),
                        rs.getString("document_quality"),
                        quotes(rs.getString("quotes"))))
                .list();
    }

    private Map<String, String> quotes(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) {
            return out;
        }
        json.readValue(raw, MAP).forEach((field, quote) -> out.put(camel(field), String.valueOf(quote)));
        return out;
    }

    private static String camel(String snake) {
        return switch (snake) {
            case "billing_cycle" -> "billingCycle";
            case "renewal_date" -> "renewalDate";
            default -> snake;
        };
    }

    private SubscriptionView card(ResultSet rs, int rowNum) throws SQLException {
        String monthly = rs.getString("monthly_display");
        OffsetDateTime verified = rs.getObject("last_verified_at", OffsetDateTime.class);
        LocalDate reminderTarget = rs.getObject("reminder_target", LocalDate.class);
        return new SubscriptionView(
                rs.getObject("id", UUID.class),
                rs.getString("merchant"),
                rs.getString("plan"),
                new SubscriptionView.Price(Money.display(rs.getBigDecimal("amount")), rs.getString("currency"),
                        rs.getString("billing_cycle")),
                monthly == null ? null : new SubscriptionView.Amount(monthly, rs.getString("monthly_currency")),
                rs.getObject("next_renewal", LocalDate.class),
                rs.getString("next_renewal_basis"),
                rs.getString("state"),
                rs.getInt("evidence_count"),
                verified == null ? null : verified.toInstant(),
                reminderTarget == null ? null : new SubscriptionView.Reminder(reminderTarget, rs.getInt("reminder_lead"),
                        rs.getObject("reminder_due", OffsetDateTime.class).toInstant(), rs.getString("reminder_state")),
                // Usage tracking does not exist yet. With no device connected this is NONE_CONNECTED
                // (§7.2) — never "0 hours". With a device, coverage is not computed yet: UNKNOWN.
                rs.getBoolean("has_device") ? "UNKNOWN" : "NONE_CONNECTED");
    }
}
