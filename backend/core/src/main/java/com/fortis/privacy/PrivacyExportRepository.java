package com.fortis.privacy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Builds the user's data export (GET /v1/privacy/export) as ONE JSON document, in ONE read-only
 * query, so every section is a consistent snapshot of the same moment.
 *
 * PostgreSQL builds the JSON itself (jsonb_build_object / to_jsonb): money stays an exact decimal
 * string (amount::text, as everywhere in the API), timestamps are ISO-8601, and JSONB columns are
 * nested as JSON, not as escaped strings.
 *
 * What is NOT exported, on purpose:
 *   - secrets and internal references: connection token references, device public keys, hashed
 *     message ids, idempotency keys, the OIDC subject;
 *   - internal processing records: analysis runs/results, agent audit rows, outbox events;
 *   - anything the app itself withholds: value levels (and their reasons) from a policy version the
 *     team has not approved (§9.4 draft gate), and recommendations from such a version, whatever
 *     their status (a draft that later EXPIRED was never presented either).
 *
 * The section list is fixed SQL written here; nothing from the request is ever put into the SQL text.
 */
@Repository
public class PrivacyExportRepository {

    public static final String FORMAT_VERSION = "fortis-export-v1";

    /** One part of the export: `sql` selects the columns (with their JSON names) of the user's rows. */
    private record Section(String name, String sql, String order) {
        boolean single() {
            return order == null;
        }
    }

    /** A list section; `order` sorts it inside the aggregate (columns of the section, as x."alias"). */
    private static Section many(String name, String order, String sql) {
        return new Section(name, sql, order);
    }

    private static Section one(String name, String sql) {
        return new Section(name, sql, null);
    }

    // Every section filters on :u (the logged-in user), so one user can never see another's rows.
    private static final List<Section> SECTIONS = List.of(
            one("profile", """
                    SELECT id, email, locale, timezone, default_currency AS "defaultCurrency", created_at AS "createdAt"
                      FROM users WHERE id = :u"""),
            one("preferences", """
                    SELECT declared_interests AS "declaredInterests", context_json AS "context",
                           preference_version AS "preferenceVersion", updated_at AS "updatedAt"
                      FROM user_preferences WHERE user_id = :u"""),
            many("consents", "x.\"grantedAt\", x.id", """
                    SELECT id, source_type AS "sourceType", purpose, scope_json AS "scope",
                           policy_version AS "policyVersion", granted_at AS "grantedAt", revoked_at AS "revokedAt"
                      FROM consents WHERE user_id = :u"""),
            many("connections", "x.\"createdAt\", x.id", """
                    SELECT id, provider, provider_account_id AS "account", status, scopes,
                           created_at AS "createdAt", last_sync_at AS "lastSyncAt", revoked_at AS "revokedAt"
                      FROM connections WHERE user_id = :u"""),
            many("receiptForwardingAddresses", "x.\"createdAt\", x.id", """
                    SELECT id, alias, created_at AS "createdAt", revoked_at AS "revokedAt"
                      FROM receipt_forwarding_addresses WHERE user_id = :u"""),
            one("reminderPreferences", """
                    SELECT renewal_lead_days AS "renewalLeadDays", updated_at AS "updatedAt"
                      FROM user_reminder_preferences WHERE user_id = :u"""),
            many("devices", "x.\"createdAt\", x.id", """
                    SELECT id, platform, usage_time_zone AS "timeZone", monitoring_started_on AS "monitoringStartedOn", last_seen_at AS "lastSeenAt", created_at AS "createdAt", revoked_at AS "revokedAt"
                      FROM devices WHERE user_id = :u"""),
            many("deviceUsageApps", "x.\"deviceId\", x.\"serviceId\"", """
                    SELECT device_id AS "deviceId", service_id AS "serviceId", subscription_id AS "subscriptionId"
                      FROM device_usage_apps WHERE user_id = :u"""),
            many("subscriptions", "x.\"createdAt\", x.id", """
                    SELECT s.id, m.normalized_name AS merchant, s.plan, s.amount::text AS amount, s.currency,
                           s.billing_cycle AS "billingCycle", s.billing_interval_count AS "billingIntervalCount",
                           s.next_renewal AS "nextRenewal", s.next_renewal_basis AS "nextRenewalBasis", s.state,
                           s.confidence::text AS confidence, s.last_verified_at AS "lastVerifiedAt",
                           s.created_at AS "createdAt", s.updated_at AS "updatedAt"
                      FROM subscriptions s JOIN merchants m ON m.id = s.merchant_id
                     WHERE s.user_id = :u"""),
            many("charges", "x.\"chargedAt\", x.id", """
                    SELECT id, subscription_id AS "subscriptionId", amount::text AS amount, currency,
                           billing_cycle AS "billingCycle", charged_at AS "chargedAt", evidence_id AS "evidenceId"
                      FROM subscription_charges WHERE user_id = :u"""),
            many("receipts", "x.\"createdAt\", x.id", """
                    SELECT e.id, e.subscription_id AS "subscriptionId", e.source_type AS "sourceType",
                           e.event_type AS "eventType", e.status, e.captured_at AS "capturedAt",
                           e.document_quality AS "documentQuality", e.provenance, e.retention_until AS "retentionUntil",
                           e.created_at AS "createdAt", t.text
                      FROM evidence e LEFT JOIN evidence_texts t ON t.evidence_id = e.id AND t.user_id = e.user_id
                     WHERE e.user_id = :u"""),
            many("discoveries", "x.\"createdAt\", x.id", """
                    SELECT id, evidence_id AS "evidenceId", proposed_fields_json AS "fields", unknown_fields AS "unknownFields",
                           quality, review_status AS "reviewStatus", reviewed_at AS "reviewedAt",
                           subscription_id AS "subscriptionId", created_at AS "createdAt"
                      FROM discovery_candidates WHERE user_id = :u"""),
            many("usage", "x.day, x.merchant, x.\"deviceId\"", """
                    SELECT u.day, m.normalized_name AS merchant, u.observed_seconds AS "observedSeconds",
                           u.coverage, u.quality, u.device_id AS "deviceId", u.service_id AS "serviceId",
                           u.subscription_id AS "subscriptionId", u.source, u.time_zone AS "timeZone",
                           u.day_coverage AS "dayCoverage", u.event_id AS "eventId"
                      FROM usage_daily u LEFT JOIN merchants m ON m.id = u.merchant_id
                     WHERE u.user_id = :u"""),
            many("questionnaires", "x.\"createdAt\", x.id", """
                    SELECT id, subscription_id AS "subscriptionId", importance, satisfaction, affordability,
                           replaceability, purpose, notes, questionnaire_version AS "questionnaireVersion",
                           created_at AS "createdAt"
                      FROM questionnaire_responses WHERE user_id = :u"""),
            many("valueAssessments", "x.\"assessedAt\", x.id", """
                    SELECT id, subscription_id AS "subscriptionId", policy_version AS "policyVersion",
                           assessed_at AS "assessedAt", usage_missing AS "usageMissing",
                           CASE WHEN policy_version = ANY(:approved) THEN level END AS level,
                           CASE WHEN policy_version = ANY(:approved) THEN evidence_quality END AS "evidenceQuality",
                           CASE WHEN policy_version = ANY(:approved) THEN reasons_json END AS reasons,
                           CASE WHEN policy_version = ANY(:approved) THEN NULL ELSE 'POLICY_NOT_APPROVED' END
                               AS "withheldReason"
                      FROM value_assessments WHERE user_id = :u"""),
            many("recommendations", "x.\"createdAt\", x.id", """
                    SELECT id, subscription_id AS "subscriptionId", action, explanation, reason_codes AS "reasonCodes",
                           status, policy_version AS "policyVersion", created_at AS "createdAt", updated_at AS "updatedAt"
                      FROM recommendations
                     WHERE user_id = :u AND status <> 'DRAFT' AND policy_version = ANY(:approved)"""),
            many("recommendationFeedback", "x.\"createdAt\", x.id", """
                    SELECT f.id, f.recommendation_id AS "recommendationId", f.helpfulness,
                           f.corrected_value_level AS "correctedValueLevel", f.user_reported_action AS "userReportedAction",
                           f.comments, f.created_at AS "createdAt"
                      FROM recommendation_feedback f WHERE f.user_id = :u"""),
            many("reminders", "x.\"dueAt\", x.id", """
                    SELECT id, subscription_id AS "subscriptionId", kind, target_date AS "targetDate",
                           lead_days AS "leadDays", due_at AS "dueAt", state, created_at AS "createdAt"
                      FROM reminders WHERE user_id = :u"""),
            many("notifications", "x.\"createdAt\", x.id", """
                    SELECT id, type, due_at AS "dueAt", sent_at AS "sentAt", delivery_status AS "deliveryStatus",
                           payload, created_at AS "createdAt", read_at AS "readAt"
                      FROM notifications WHERE user_id = :u"""),
            many("chatMessages", "x.\"createdAt\", x.id", """
                    SELECT m.id, m.session_id AS "sessionId", m.role, m.content, m.created_at AS "createdAt"
                      FROM chat_messages m WHERE m.user_id = :u"""));

    private static final String EXPORT_SQL = "SELECT jsonb_build_object("
            + "'formatVersion', CAST(:format AS text), 'exportedAt', CAST(:now AS timestamptz), "
            + SECTIONS.stream().map(PrivacyExportRepository::part).collect(Collectors.joining(", "))
            + ")::text";

    private static String part(Section s) {
        String body = s.single()
                ? "(SELECT to_jsonb(x) FROM (" + s.sql() + ") x)"
                // The order goes INSIDE the aggregate: PostgreSQL does not promise to keep a subquery's order.
                : "COALESCE((SELECT jsonb_agg(to_jsonb(x) ORDER BY " + s.order() + ") FROM (" + s.sql() + ") x), '[]'::jsonb)";
        return "'" + s.name() + "', " + body;
    }

    private final JdbcClient jdbc;

    public PrivacyExportRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The section names, in order (for tests and docs). */
    public static List<String> sectionNames() {
        return SECTIONS.stream().map(Section::name).toList();
    }

    /**
     * @param approvedPolicyVersions value-policy versions the team approved; levels of any other
     *                               version are withheld, exactly as GET .../value-assessment does
     * @return the export as JSON text
     */
    public String export(UUID userId, Instant now, List<String> approvedPolicyVersions) {
        return jdbc.sql(EXPORT_SQL)
                .param("u", userId)
                .param("format", FORMAT_VERSION)
                .param("now", java.sql.Timestamp.from(now))
                .param("approved", approvedPolicyVersions.toArray(String[]::new))
                .query(String.class)
                .single();
    }
}
