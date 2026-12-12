package com.fortis.database;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.CRC32;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Explicit conversion for the released competing V11-V13 database history.
 *
 * <p>This is deliberately outside Flyway's normal migration location. It accepts only the exact
 * V1-V13 history and schema fingerprint documented in database/compatibility/README.md. It
 * reconciles V19-V21 effects transactionally, preserves a snapshot of the three original history
 * rows, then lets Flyway apply the missing canonical V11-V18 migrations and V22. It never repairs
 * Flyway history and never changes a user table's records except for forward-compatible backfills.
 */
public final class LegacyMigrationCompatibility {
    private static final String HISTORY = "public.flyway_schema_history";
    private static final String AUDIT = "public.fortis_migration_conversion_audit";
    private static final int CONVERTER_VERSION = 1;
    private static final long LOCK_KEY = 5_206_304_431_912_881L;
    private static final Map<Integer, String> LEGACY_SCRIPTS = Map.of(
            11, "V11__privacy_and_provenance.sql",
            12, "V12__delivery_charges_identity_and_retention.sql",
            13, "V13__preserve_chat_retention_deadlines.sql");
    private static final Map<Integer, String> TARGET_SCRIPTS = Map.of(
            19, "V19__privacy_and_provenance.sql",
            20, "V20__delivery_charges_identity_and_retention.sql",
            21, "V21__preserve_chat_retention_deadlines.sql");

    private final DataSource dataSource;
    private final Path repositoryRoot;
    private final String confirmedDatabase;

    LegacyMigrationCompatibility(DataSource dataSource, Path repositoryRoot, String confirmedDatabase) {
        this.dataSource = Objects.requireNonNull(dataSource);
        this.repositoryRoot = Objects.requireNonNull(repositoryRoot);
        this.confirmedDatabase = Objects.requireNonNull(confirmedDatabase);
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseArgs(args);
        String action = options.get("action");
        String confirmedDatabase = options.get("confirm-database");
        if (!List.of("preflight", "convert", "resume").contains(action) || confirmedDatabase == null) {
            throw new IllegalArgumentException("Usage: LegacyMigrationCompatibility "
                    + "--action=preflight|convert|resume --confirm-database=<exact PostgreSQL database name>");
        }

        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.postgresql.Driver");
        dataSource.setUrl(requiredEnv("FORTIS_DB_URL"));
        dataSource.setUsername(requiredEnv("FORTIS_DB_USER"));
        dataSource.setPassword(requiredEnv("FORTIS_DB_PASSWORD"));
        Path root = findRepositoryRoot(Path.of("").toAbsolutePath());
        LegacyMigrationCompatibility converter = new LegacyMigrationCompatibility(dataSource, root, confirmedDatabase);

        switch (action) {
            case "preflight" -> converter.preflight();
            case "convert" -> converter.convert();
            case "resume" -> converter.resume();
            default -> throw new IllegalStateException("Unsupported action");
        }
    }

    void preflight() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                assertTargetDatabase(connection);
                validateLegacyHistory(connection);
                validateLegacySchema(connection);
                connection.rollback();
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }
        System.out.println("PASS: exact competing V1-V13 history and legacy schema recognized; no data changed.");
    }

    void convert() throws Exception {
        boolean alreadyConverted;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                assertTargetDatabase(connection);
                lockConversion(connection);
                alreadyConverted = tableExists(connection, AUDIT);
                if (alreadyConverted) {
                    throw new IllegalStateException("A conversion audit already exists. Use --action=resume to "
                            + "finish Flyway migrations, or stop for manual review if this conversion was not expected.");
                }
                validateLegacyHistory(connection);
                validateLegacySchema(connection);

                Map<Integer, Integer> targetChecksums = resolvedChecksums();
                executeConversionSql(connection);
                validateConvertedSchema(connection);
                writeAudit(connection);
                remapLegacyHistory(connection, targetChecksums);
                connection.commit();
            } catch (Exception failure) {
                connection.rollback();
                throw failure;
            }
        }

        System.out.println("Legacy schema conversion committed with an audit record. Applying canonical Flyway migrations...");
        migrateOutOfOrder();
    }

    void resume() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            assertTargetDatabase(connection);
            if (!tableExists(connection, AUDIT)) {
                throw new IllegalStateException("No conversion audit exists; --resume is only valid after a committed conversion.");
            }
            validateAuditAndConvertedHistory(connection);
            validateConvertedSchema(connection);
        }
        System.out.println("Verified the committed conversion audit and converted schema. Resuming Flyway...");
        migrateOutOfOrder();
    }

    private void migrateOutOfOrder() throws SQLException {
        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                // The three verified legacy integrity rows are now represented as V19-V21.
                // Canonical V11-V18 must therefore be applied below the database's current version.
                .outOfOrder(true)
                .load();
        flyway.migrate();
        flyway.validate();
        assertLatestHistory(flyway);
        System.out.println("PASS: Flyway validated and applied the canonical migration chain through V22.");
    }

    private void assertTargetDatabase(Connection connection) throws SQLException {
        String actual;
        int serverVersion;
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT current_database(), current_setting('server_version_num')::integer")) {
            result.next();
            actual = result.getString(1);
            serverVersion = result.getInt(2);
        }
        if (!confirmedDatabase.equals(actual)) {
            throw new IllegalStateException("Database confirmation mismatch: connected to '" + actual
                    + "' but --confirm-database named '" + confirmedDatabase + "'. No changes made.");
        }
        if (serverVersion < 170000) {
            throw new IllegalStateException("Legacy conversion requires PostgreSQL 17 or later; server_version_num="
                    + serverVersion + ". No changes made.");
        }
        if (!"public".equals(currentSchema(connection))) {
            throw new IllegalStateException("Expected the Flyway history and schema in public; current_schema() is '"
                    + currentSchema(connection) + "'. No changes made.");
        }
    }

    private static String currentSchema(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT current_schema()")) {
            result.next();
            return result.getString(1);
        }
    }

    private static void lockConversion(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            statement.setLong(1, LOCK_KEY);
            statement.execute();
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("LOCK TABLE " + HISTORY + " IN ACCESS EXCLUSIVE MODE");
        }
    }

    private void validateLegacyHistory(Connection connection) throws Exception {
        if (!tableExists(connection, HISTORY)) {
            throw new IllegalStateException("No public.flyway_schema_history exists. This database has an unknown or non-Flyway history.");
        }
        List<HistoryRow> rows = readHistory(connection);
        if (rows.size() != 13) {
            throw new IllegalStateException("Expected exactly 13 successful SQL migrations (V1-V13), found " + rows.size()
                    + ". Partial, newer, or unknown histories are not automatically compatible.");
        }
        Map<Integer, Integer> canonicalChecksums = checksumsIn("database/migrations", 1, 10);
        Map<Integer, Integer> legacyChecksums = legacyChecksums();
        for (int i = 0; i < rows.size(); i++) {
            HistoryRow row = rows.get(i);
            int version = i + 1;
            String expectedScript = version <= 10
                    ? migrationScript(version, "database/migrations") : LEGACY_SCRIPTS.get(version);
            String expectedDescription = description(expectedScript);
            int expectedChecksum = version <= 10 ? canonicalChecksums.get(version) : legacyChecksums.get(version);
            if (row.installedRank() != version || !Integer.toString(version).equals(row.version())
                    || !"SQL".equals(row.type()) || !expectedScript.equals(row.script())
                    || !expectedDescription.equals(row.description()) || !row.success()
                    || !Objects.equals(expectedChecksum, row.checksum())) {
                throw new IllegalStateException("Migration history does not match the reviewed legacy sequence at V" + version
                        + ". Expected successful " + expectedScript + " with its reviewed checksum. No compatibility guess was made.");
            }
        }
    }

    private void validateLegacySchema(Connection connection) throws SQLException {
        List<String> required = List.of(
                "public.users", "public.connections", "public.consents", "public.email_scan_runs",
                "public.email_message_refs", "public.outbox_events", "public.chat_messages",
                "public.chat_message_contents", "public.chat_message_sources", "public.recommendation_sources",
                "public.recommendations", "public.research_findings", "public.usage_daily", "public.reminders");
        for (String table : required) {
            if (!tableExists(connection, table)) {
                throw new IllegalStateException("Legacy history/schema mismatch: expected " + table + ". No changes made.");
            }
        }
        for (String absent : List.of("public.connection_secrets", "public.oauth_states", "public.research_lookups",
                "public.workflow_runs", "public.news_checks")) {
            if (tableExists(connection, absent)) {
                throw new IllegalStateException("Schema contains " + absent
                        + ", which is outside the reviewed V1-V13 legacy fingerprint. No changes made.");
            }
        }
        if (columnExists(connection, "chat_messages", "content")) {
            throw new IllegalStateException("Legacy V11 should have moved chat text out of chat_messages.content; schema is partial or unknown.");
        }
        for (String[] column : List.of(
                new String[] {"connections", "consent_id"},
                new String[] {"email_scan_runs", "consent_id"},
                new String[] {"outbox_events", "user_id"},
                new String[] {"chat_messages", "content_ref"},
                new String[] {"chat_messages", "content_purged_at"},
                new String[] {"chat_messages", "tool_versions_json"},
                new String[] {"notifications", "attempt_count"})) {
            if (!columnExists(connection, column[0], column[1])) {
                throw new IllegalStateException("Legacy schema is missing " + column[0] + "." + column[1] + ". No changes made.");
            }
        }
        if (!indexDefinitionContains(connection, "usage_event_once_idx", "(user_id, device_id, event_id)")) {
            throw new IllegalStateException("Legacy usage_event_once_idx does not match the reviewed per-device V11 definition.");
        }
        if (!columnNotNull(connection, "chat_sessions", "retention_until")) {
            throw new IllegalStateException("Legacy chat session retention shape is incomplete; manual review is required.");
        }
    }

    private void validateConvertedSchema(Connection connection) throws SQLException {
        // Canonical V11-V13 may be pending until Flyway runs; this check is only for V19-V21 effects.
        for (String table : List.of("public.chat_message_contents", "public.chat_message_sources", "public.recommendation_sources")) {
            if (!tableExists(connection, table)) {
                throw new IllegalStateException("Converted schema is missing " + table + ".");
            }
        }
        if (!columnExists(connection, "chat_messages", "content")
                || !constraintExists(connection, "chat_messages", "chat_messages_content_length")
                || !indexDefinitionContains(connection, "usage_event_once_idx", "(user_id, event_id)")) {
            throw new IllegalStateException("Converted schema verification failed for chat compatibility or user-wide event identity.");
        }
        Map<String, List<String>> constraintsByTable = Map.of(
                "consents", List.of("consents_user_id_unique"),
                "connections", List.of("connections_consent_owner_fk"),
                "email_scan_runs", List.of("scan_runs_consent_owner_fk"),
                "outbox_events", List.of("outbox_user_fk", "outbox_user_id_id_unique"),
                "notifications", List.of("notifications_attempt_count_nonnegative"),
                "recommendation_sources", List.of("recommendation_sources_recommendation_fk",
                        "recommendation_sources_evidence_fk", "recommendation_sources_research_fk",
                        "recommendation_sources_one_source"),
                "chat_messages", List.of("chat_messages_user_id_unique", "chat_messages_content_reference_valid",
                        "chat_messages_tool_versions_object"),
                "chat_message_contents", List.of("chat_message_contents_pk", "chat_message_contents_owner_fk",
                        "chat_message_contents_length", "chat_message_contents_retention"),
                "chat_message_sources", List.of("chat_sources_message_fk", "chat_sources_evidence_fk",
                        "chat_sources_research_fk", "chat_sources_assessment_fk", "chat_sources_recommendation_fk",
                        "chat_sources_exactly_one_source"),
                "reminders", List.of("reminders_outbox_owner_fk"));
        for (Map.Entry<String, List<String>> table : constraintsByTable.entrySet()) {
            for (String constraint : table.getValue()) {
                if (!constraintExists(connection, table.getKey(), constraint)) {
                    throw new IllegalStateException("Converted schema is missing constraint " + constraint + ".");
                }
            }
        }
        Map<String, String> indexes = Map.ofEntries(
                Map.entry("outbox_by_user_idx", "(user_id, created_at DESC)"),
                Map.entry("recommendation_sources_evidence_unique_idx", "(user_id, recommendation_id, evidence_id)"),
                Map.entry("recommendation_sources_research_unique_idx", "(user_id, recommendation_id, research_finding_id)"),
                Map.entry("chat_message_contents_expiry_idx", "(retention_until)"),
                Map.entry("chat_sources_by_message_idx", "(user_id, message_id)"),
                Map.entry("outbox_terminal_retention_idx", "(processed_at, id)"),
                Map.entry("outbox_unprocessed_claim_idx", "(event_type, available_at, created_at)"),
                Map.entry("chat_sources_evidence_once_idx", "(user_id, message_id, evidence_id)"),
                Map.entry("chat_sources_research_once_idx", "(user_id, message_id, research_finding_id)"),
                Map.entry("chat_sources_assessment_once_idx", "(user_id, message_id, assessment_id)"),
                Map.entry("chat_sources_recommendation_once_idx", "(user_id, message_id, recommendation_id)"),
                Map.entry("users_email_ci_unique_idx", "(lower(email))"));
        for (Map.Entry<String, String> index : indexes.entrySet()) {
            if (!indexDefinitionContains(connection, index.getKey(), index.getValue())) {
                throw new IllegalStateException("Converted schema is missing or has a different definition for index "
                        + index.getKey() + ".");
            }
        }
        Map<String, List<String>> triggersByTable = Map.ofEntries(
                Map.entry("connections", List.of("gmail_connection_requires_active_consent", "connection_revocation_cancels_scans")),
                Map.entry("consents", List.of("consent_revocation_disables_gmail")),
                Map.entry("email_scan_runs", List.of("email_scan_requires_active_consent")),
                Map.entry("email_message_refs", List.of("email_message_requires_authorized_scan")),
                Map.entry("chat_messages", List.of("chat_inline_reference", "chat_inline_content",
                        "chat_message_content_reference_resolves")),
                Map.entry("chat_message_contents", List.of("deleted_chat_content_clears_reference")),
                Map.entry("reminders", List.of("reminders_outbox_link_valid")),
                Map.entry("users", List.of("users_normalize_user_email")),
                Map.entry("subscriptions", List.of("subscriptions_touch_updated_at")),
                Map.entry("user_preferences", List.of("user_preferences_touch_updated_at")),
                Map.entry("recommendations", List.of("recommendations_touch_updated_at")),
                Map.entry("service_identity_map", List.of("service_identity_map_touch_updated_at")));
        for (Map.Entry<String, List<String>> table : triggersByTable.entrySet()) {
            for (String trigger : table.getValue()) {
                if (!triggerExists(connection, table.getKey(), trigger)) {
                    throw new IllegalStateException("Converted schema is missing trigger " + trigger + ".");
                }
            }
        }
        for (String trigger : List.of("chat_inline_reference", "chat_inline_content")) {
            if (!triggerExists(connection, "chat_messages", trigger)) {
                throw new IllegalStateException("Converted schema is missing trigger " + trigger + ".");
            }
        }
        String authorize = functionDefinition(connection, "fortis_assert_email_scan_authorized");
        if (!authorize.contains("scope_json") || !authorize.contains("provider")) {
            throw new IllegalStateException("Converted Gmail authorization function is not provider-scoped.");
        }
        if (exists(connection, "SELECT 1 FROM outbox_events o WHERE o.user_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM users u WHERE u.id=o.user_id)")) {
            throw new IllegalStateException("Converted outbox contains an owner without a user row.");
        }
        if (exists(connection, "SELECT 1 FROM usage_daily WHERE event_id IS NOT NULL GROUP BY user_id,event_id HAVING count(*)>1")) {
            throw new IllegalStateException("Converted usage event identity is not unique per user.");
        }
        if (exists(connection, "SELECT 1 FROM chat_messages m WHERE m.content IS NOT NULL AND (m.content_ref IS NULL OR NOT EXISTS (SELECT 1 FROM chat_message_contents c WHERE c.user_id=m.user_id AND c.message_id=m.id AND c.content=m.content))")) {
            throw new IllegalStateException("Converted inline and retained chat content differ.");
        }
        if (exists(connection, """
                SELECT 1 FROM connections c LEFT JOIN consents co ON co.user_id=c.user_id AND co.id=c.consent_id
                 WHERE c.provider='GMAIL' AND c.status='ACTIVE'
                   AND (co.id IS NULL OR co.source_type<>'EMAIL_RECEIPT' OR co.purpose<>'DISCOVERY'
                        OR COALESCE(co.scope_json->>'provider','GMAIL')<>'GMAIL' OR co.revoked_at IS NOT NULL)
                """)) {
            throw new IllegalStateException("A Gmail connection is not bound to an active provider-scoped consent.");
        }
        if (exists(connection, """
                SELECT 1 FROM chat_message_contents c JOIN chat_messages m ON m.user_id=c.user_id AND m.id=c.message_id
                JOIN chat_sessions s ON s.user_id=m.user_id AND s.id=m.session_id
                 WHERE c.retention_until>s.retention_until
                    OR (s.retention_until<m.created_at)
                """)) {
            throw new IllegalStateException("A retained chat content row exceeds its session deadline.");
        }
        if (exists(connection, """
                SELECT 1 FROM reminders r LEFT JOIN outbox_events o ON o.id=r.outbox_event_id
                 WHERE r.outbox_event_id IS NOT NULL
                   AND (o.id IS NULL OR o.user_id IS DISTINCT FROM r.user_id
                        OR o.aggregate_id IS DISTINCT FROM r.id OR o.event_type<>'REMINDER_DUE')
                """)) {
            throw new IllegalStateException("A reminder does not reference its own delivery event.");
        }
    }

    private void validateAuditAndConvertedHistory(Connection connection) throws Exception {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT count(*) FROM " + AUDIT + " WHERE converter_version=" + CONVERTER_VERSION)) {
            result.next();
            if (result.getInt(1) != 1) {
                throw new IllegalStateException("Expected exactly one reviewed conversion audit row for converter version " + CONVERTER_VERSION + ".");
            }
        }
        List<HistoryRow> rows = readHistory(connection);
        Map<String, HistoryRow> byVersion = new HashMap<>();
        for (HistoryRow row : rows) byVersion.put(row.version(), row);
        Map<Integer, Integer> checksums = resolvedChecksums();
        for (int version = 19; version <= 21; version++) {
            HistoryRow row = byVersion.get(Integer.toString(version));
            String script = TARGET_SCRIPTS.get(version);
            if (row == null || !row.success() || !"SQL".equals(row.type()) || !script.equals(row.script())
                    || !description(script).equals(row.description())
                    || !Objects.equals(checksums.get(version), row.checksum())) {
                throw new IllegalStateException("Converted migration record V" + version + " is not the reviewed canonical record.");
            }
        }
    }

    private void executeConversionSql(Connection connection) throws Exception {
        Path script = repositoryRoot.resolve("database/compatibility/convert_competing_v11_v13.sql");
        String text = Files.readString(script, StandardCharsets.UTF_8);
        for (String statementText : text.split("(?m)^-- @statement\\s*$")) {
            String sql = statementText.strip();
            if (!sql.isEmpty()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute(sql);
                }
            }
        }
    }

    private void writeAudit(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE public.fortis_migration_conversion_audit (
                        conversion_id UUID PRIMARY KEY,
                        converter_version INTEGER NOT NULL,
                        source_database TEXT NOT NULL,
                        original_rows JSONB NOT NULL,
                        converted_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
                        CONSTRAINT fortis_migration_conversion_version_check CHECK (converter_version > 0)
                    )
                    """);
        }
        String originalRows;
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("""
                     SELECT jsonb_agg(jsonb_build_object(
                         'installed_rank',installed_rank,'version',version,'description',description,
                         'type',type,'script',script,'checksum',checksum,'installed_by',installed_by,
                         'installed_on',installed_on,'execution_time',execution_time,'success',success)
                         ORDER BY installed_rank)::text
                       FROM public.flyway_schema_history WHERE version IN ('11','12','13')
                     """)) {
            result.next();
            originalRows = result.getString(1);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO " + AUDIT + " (conversion_id,converter_version,source_database,original_rows) VALUES (?,?,?,?::jsonb)")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setInt(2, CONVERTER_VERSION);
            statement.setString(3, confirmedDatabase);
            statement.setString(4, originalRows);
            statement.executeUpdate();
        }
    }

    private void remapLegacyHistory(Connection connection, Map<Integer, Integer> checksums) throws SQLException {
        for (int oldVersion = 11; oldVersion <= 13; oldVersion++) {
            int newVersion = oldVersion + 8;
            String script = TARGET_SCRIPTS.get(newVersion);
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE public.flyway_schema_history
                       SET version=?, description=?, script=?, checksum=?
                     WHERE version=? AND success=true
                    """)) {
                statement.setString(1, Integer.toString(newVersion));
                statement.setString(2, description(script));
                statement.setString(3, script);
                statement.setInt(4, checksums.get(newVersion));
                statement.setString(5, Integer.toString(oldVersion));
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Expected one legacy Flyway history row V" + oldVersion + " to remap.");
                }
            }
        }
    }

    private Map<Integer, Integer> resolvedChecksums() throws Exception {
        Flyway flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load();
        Map<Integer, Integer> result = new HashMap<>();
        for (MigrationInfo info : flyway.info().all()) {
            if (info.getVersion() != null && info.getResolvedChecksum() != null) {
                result.put(Integer.parseInt(info.getVersion().getVersion()), info.getResolvedChecksum());
            }
        }
        for (int version = 1; version <= 22; version++) {
            if (!result.containsKey(version)) {
                throw new IllegalStateException("Could not resolve the canonical Flyway checksum for V" + version + ".");
            }
        }
        return result;
    }

    private Map<Integer, Integer> checksumsIn(String relativeDirectory, int first, int last) throws IOException {
        Map<Integer, Integer> result = new HashMap<>();
        for (int version = first; version <= last; version++) {
            result.put(version, flywayChecksum(repositoryRoot.resolve(relativeDirectory).resolve(migrationScript(version, relativeDirectory))));
        }
        return result;
    }

    private Map<Integer, Integer> legacyChecksums() throws IOException {
        Map<Integer, Integer> result = new HashMap<>();
        for (Map.Entry<Integer, String> entry : LEGACY_SCRIPTS.entrySet()) {
            result.put(entry.getKey(), flywayChecksum(repositoryRoot.resolve("database/compatibility/legacy").resolve(entry.getValue())));
        }
        return result;
    }

    private static int flywayChecksum(Path path) throws IOException {
        CRC32 crc = new CRC32();
        try (BufferedReader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            boolean first = true;
            while ((line = reader.readLine()) != null) {
                if (first && line.startsWith("\uFEFF")) line = line.substring(1);
                first = false;
                crc.update(line.getBytes(StandardCharsets.UTF_8));
            }
        }
        return (int) crc.getValue();
    }

    private static String migrationScript(int version, String ignoredDirectory) {
        return switch (version) {
            case 1 -> "V1__core_tables.sql";
            case 2 -> "V2__usage_tables.sql";
            case 3 -> "V3__analysis_and_value.sql";
            case 4 -> "V4__recommendation_tables.sql";
            case 5 -> "V5__catalog_and_notifications.sql";
            case 6 -> "V6__audit_and_outbox.sql";
            case 7 -> "V7__discovery_and_chat.sql";
            case 8 -> "V8__ownership_and_traceability.sql";
            case 9 -> "V9__renewal_date_basis.sql";
            case 10 -> "V10__consent_one_active.sql";
            default -> throw new IllegalArgumentException("No canonical migration script V" + version);
        };
    }

    private static String description(String script) {
        return script.substring(script.indexOf("__") + 2, script.length() - ".sql".length()).replace('_', ' ');
    }

    private static List<HistoryRow> readHistory(Connection connection) throws SQLException {
        List<HistoryRow> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("""
                     SELECT installed_rank,version,description,type,script,checksum,success
                       FROM public.flyway_schema_history ORDER BY installed_rank
                     """)) {
            while (result.next()) {
                rows.add(new HistoryRow(result.getInt("installed_rank"), result.getString("version"),
                        result.getString("description"), result.getString("type"), result.getString("script"),
                        (Integer) result.getObject("checksum"), result.getBoolean("success")));
            }
        }
        return rows;
    }

    private static void assertLatestHistory(Flyway flyway) throws SQLException {
        try (Connection connection = flyway.getConfiguration().getDataSource().getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("""
                     SELECT count(*), count(*) FILTER (WHERE success), max(version::integer)
                       FROM public.flyway_schema_history
                     """)) {
            result.next();
            if (result.getInt(1) != 22 || result.getInt(2) != 22 || result.getInt(3) != 22) {
                throw new IllegalStateException("Flyway did not finish a validated V1-V22 history.");
            }
        }
    }

    private static boolean tableExists(Connection connection, String qualifiedName) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            statement.setString(1, qualifiedName);
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    private static boolean columnExists(Connection connection, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (SELECT 1 FROM information_schema.columns
                                WHERE table_schema='public' AND table_name=? AND column_name=?)
                """)) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    private static boolean columnNotNull(Connection connection, String table, String column) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT is_nullable='NO' FROM information_schema.columns
                 WHERE table_schema='public' AND table_name=? AND column_name=?
                """)) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet result = statement.executeQuery()) { return result.next() && result.getBoolean(1); }
        }
    }

    private static boolean constraintExists(Connection connection, String table, String name) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (SELECT 1 FROM pg_constraint
                                WHERE conrelid=to_regclass(?) AND conname=?)
                """)) {
            statement.setString(1, "public." + table);
            statement.setString(2, name);
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    private static boolean triggerExists(Connection connection, String table, String trigger) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (SELECT 1 FROM pg_trigger
                                WHERE tgrelid=to_regclass(?) AND tgname=? AND NOT tgisinternal)
                """)) {
            statement.setString(1, "public." + table);
            statement.setString(2, trigger);
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    private static boolean indexDefinitionContains(Connection connection, String index, String fragment) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT EXISTS (SELECT 1 FROM pg_indexes
                                WHERE schemaname='public' AND indexname=? AND indexdef LIKE ?)
                """)) {
            statement.setString(1, index);
            statement.setString(2, "%" + fragment + "%");
            try (ResultSet result = statement.executeQuery()) { result.next(); return result.getBoolean(1); }
        }
    }

    private static String functionDefinition(Connection connection, String function) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT pg_get_functiondef(p.oid) FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
                 WHERE n.nspname='public' AND p.proname=? ORDER BY p.oid LIMIT 1
                """)) {
            statement.setString(1, function);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new IllegalStateException("Missing function " + function);
                return result.getString(1);
            }
        }
    }

    private static boolean exists(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            return result.next();
        }
    }

    private static Path findRepositoryRoot(Path start) {
        for (Path path = start; path != null; path = path.getParent()) {
            if (Files.isDirectory(path.resolve("database/migrations"))) return path;
        }
        throw new IllegalStateException("Run this tool from the Fortis repository or one of its subdirectories.");
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Required environment variable " + name + " is not set.");
        return value;
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> result = new HashMap<>();
        for (String argument : args) {
            if (!argument.startsWith("--") || !argument.contains("=")) {
                throw new IllegalArgumentException("Expected --key=value arguments.");
            }
            String[] parts = argument.substring(2).split("=", 2);
            result.put(parts[0], parts[1]);
        }
        return result;
    }

    private record HistoryRow(int installedRank, String version, String description, String type,
                              String script, Integer checksum, boolean success) { }
}
