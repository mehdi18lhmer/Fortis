package com.fortis.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class LegacyMigrationCompatibilityIntegrationTest {
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("postgres:17-alpine"));
    private static final Path ROOT = repositoryRoot();

    @Test
    void freshCanonicalDatabaseRunsV1ThroughLatestAndValidates() throws Exception {
        try (Database database = database()) {
            Flyway flyway = canonical(database.dataSource());
            flyway.migrate();
            flyway.validate();
            assertLatestV22(database.dataSource());
        }
    }

    @Test
    void canonicalV1ThroughV18DatabaseUpgradesWithoutConversion() throws Exception {
        try (Database database = database()) {
            Flyway through18 = Flyway.configure().dataSource(database.dataSource())
                    .locations(migrationLocation()).target(MigrationVersion.fromVersion("18")).load();
            through18.migrate();
            execute(database.dataSource(), "INSERT INTO users(id,identity_ref) VALUES "
                    + "('00000000-0000-4000-8000-000000000031','canonical-upgrade-fixture')");
            canonical(database.dataSource()).migrate();
            canonical(database.dataSource()).validate();
            assertLatestV22(database.dataSource());
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM users WHERE identity_ref='canonical-upgrade-fixture'"))
                    .isEqualTo(1);
            assertThat(tableExists(database.dataSource(), "fortis_migration_conversion_audit")).isFalse();
        }
    }

    @Test
    void exactCompetingHistoryConvertsDataAndThenRunsCanonicalMigrations() throws Exception {
        try (Database database = database()) {
            Flyway through10 = Flyway.configure().dataSource(database.dataSource())
                    .locations(migrationLocation()).target(MigrationVersion.fromVersion("10")).load();
            through10.migrate();
            insertLegacyProductionLikeRows(database.dataSource());
            legacy(database.dataSource(), 13).migrate();

            LegacyMigrationCompatibility converter = converter(database);
            converter.preflight();
            converter.convert();

            assertLatestV22(database.dataSource());
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM users WHERE identity_ref='legacy-user'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM subscriptions WHERE id='30000000-0000-4000-8000-000000000031'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT (content='legacy retained chat text')::int FROM chat_messages "
                    + "WHERE id='f1000000-0000-4000-8000-000000000031'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM chat_message_contents "
                    + "WHERE message_id='f1000000-0000-4000-8000-000000000031' "
                    + "AND content='legacy retained chat text'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM outbox_events "
                    + "WHERE idempotency_key='legacy-snake-owner' "
                    + "AND user_id='00000000-0000-4000-8000-000000000031'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT (retention_until > now() + interval '80 days')::int "
                    + "FROM chat_sessions WHERE id='f0000000-0000-4000-8000-000000000031'"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM fortis_migration_conversion_audit "
                    + "WHERE converter_version=1 AND jsonb_array_length(original_rows)=3"))
                    .isEqualTo(1);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM flyway_schema_history "
                    + "WHERE version IN ('19','20','21') AND success"))
                    .isEqualTo(3);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM flyway_schema_history "
                    + "WHERE version IN ('11','12','13') AND success"))
                    .isEqualTo(3);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM pg_constraint WHERE conname IN "
                    + "('outbox_user_fk','reminders_outbox_owner_fk','chat_messages_content_length')"))
                    .isEqualTo(3);
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM pg_indexes WHERE schemaname='public' "
                    + "AND indexname IN ('usage_event_once_idx','outbox_terminal_retention_idx','chat_sources_assessment_once_idx')"))
                    .isEqualTo(3);
            canonical(database.dataSource()).validate();

            assertThatThrownBy(converter::convert)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("audit already exists");
            converter.resume();
            assertLatestV22(database.dataSource());
        }
    }

    @Test
    void incompleteLegacyHistoryIsRejectedWithoutSchemaOrHistoryChanges() throws Exception {
        try (Database database = database()) {
            Flyway.configure().dataSource(database.dataSource()).locations(migrationLocation())
                    .target(MigrationVersion.fromVersion("10")).load().migrate();
            legacy(database.dataSource(), 12).migrate();
            assertThatThrownBy(converter(database)::preflight)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("exactly 13");
            assertThat(tableExists(database.dataSource(), "fortis_migration_conversion_audit")).isFalse();
            assertThat(scalar(database.dataSource(), "SELECT count(*) FROM flyway_schema_history"))
                    .isEqualTo(12);
        }
    }

    @Test
    void unknownLegacyChecksumIsRejectedWithoutRepairingHistory() throws Exception {
        try (Database database = database()) {
            Flyway.configure().dataSource(database.dataSource()).locations(migrationLocation())
                    .target(MigrationVersion.fromVersion("10")).load().migrate();
            legacy(database.dataSource(), 13).migrate();
            execute(database.dataSource(), "UPDATE flyway_schema_history SET checksum=checksum+1 WHERE version='12'");
            assertThatThrownBy(converter(database)::preflight)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("V12");
            assertThat(scalar(database.dataSource(), "SELECT checksum FROM flyway_schema_history WHERE version='12'"))
                    .isNotNull();
            assertThat(tableExists(database.dataSource(), "fortis_migration_conversion_audit")).isFalse();
        }
    }

    private static LegacyMigrationCompatibility converter(Database database) {
        return new LegacyMigrationCompatibility(database.dataSource(), ROOT, database.name());
    }

    private static Flyway canonical(DataSource dataSource) {
        return Flyway.configure().dataSource(dataSource).locations(migrationLocation()).load();
    }

    private static Flyway legacy(DataSource dataSource, String target) {
        return Flyway.configure().dataSource(dataSource).locations(legacyLocation())
                .ignoreMigrationPatterns("*:missing").target(MigrationVersion.fromVersion(target)).load();
    }

    private static Flyway legacy(DataSource dataSource, int target) {
        return legacy(dataSource, Integer.toString(target));
    }

    private static String migrationLocation() {
        return "filesystem:" + ROOT.resolve("database/migrations");
    }

    private static String legacyLocation() {
        return "filesystem:" + ROOT.resolve("database/compatibility/legacy");
    }

    private static Database database() throws Exception {
        if (!POSTGRES.isRunning()) POSTGRES.start();
        String name = "legacy_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl().replace(POSTGRES.getDatabaseName(), name));
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        return new Database(name, dataSource);
    }

    private static void insertLegacyProductionLikeRows(DataSource dataSource) throws Exception {
        execute(dataSource, """
                INSERT INTO users(id,identity_ref) VALUES ('00000000-0000-4000-8000-000000000031','legacy-user');
                INSERT INTO merchants(id,normalized_name) VALUES ('20000000-0000-4000-8000-000000000031','legacy-merchant');
                INSERT INTO subscriptions(id,user_id,merchant_id,amount,currency,state)
                VALUES ('30000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        '20000000-0000-4000-8000-000000000031',12.50,'USD','CONFIRMED_BILLING');
                INSERT INTO consents(id,user_id,source_type,purpose,policy_version)
                VALUES ('11000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        'EMAIL_RECEIPT','DISCOVERY','legacy-v1');
                INSERT INTO connections(id,user_id,provider,status,scopes)
                VALUES ('12000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        'GMAIL','ACTIVE','[]');
                INSERT INTO devices(id,user_id,platform) VALUES
                ('10000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031','ANDROID');
                INSERT INTO usage_daily(id,user_id,device_id,merchant_id,day,observed_seconds,coverage,event_id)
                VALUES ('50000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        '10000000-0000-4000-8000-000000000031','20000000-0000-4000-8000-000000000031',
                        current_date,60,'PARTIAL','legacy-usage-event');
                INSERT INTO chat_sessions(id,user_id,created_at,retention_until)
                VALUES ('f0000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        now(),now()+interval '120 days');
                INSERT INTO chat_messages(id,user_id,session_id,role,content,created_at)
                VALUES ('f1000000-0000-4000-8000-000000000031','00000000-0000-4000-8000-000000000031',
                        'f0000000-0000-4000-8000-000000000031','USER','legacy retained chat text',now());
                INSERT INTO outbox_events(idempotency_key,event_type,aggregate_id,payload) VALUES
                ('legacy-camel-owner','ANALYSIS_REQUESTED','30000000-0000-4000-8000-000000000031',
                 '{"userId":"00000000-0000-4000-8000-000000000031"}'),
                ('legacy-snake-owner','ANALYSIS_REQUESTED','30000000-0000-4000-8000-000000000031',
                 '{"user_id":"00000000-0000-4000-8000-000000000031"}');
                """);
    }

    private static void execute(DataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static int scalar(DataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getInt(1);
        }
    }

    private static boolean tableExists(DataSource dataSource, String table) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT to_regclass('public." + table + "') IS NOT NULL")) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static void assertLatestV22(DataSource dataSource) throws Exception {
        assertThat(scalar(dataSource, "SELECT count(*) FROM flyway_schema_history WHERE success"))
                .isEqualTo(22);
        assertThat(scalar(dataSource, "SELECT max(version::integer) FROM flyway_schema_history WHERE success"))
                .isEqualTo(22);
    }

    private static Path repositoryRoot() {
        Path current = Path.of("").toAbsolutePath();
        while (current != null && !Files.isDirectory(current.resolve("database/migrations"))) current = current.getParent();
        if (current == null) throw new IllegalStateException("Fortis repository root not found from test working directory.");
        return current;
    }

    private record Database(String name, DataSource dataSource) implements AutoCloseable {
        @Override public void close() { }
    }
}
