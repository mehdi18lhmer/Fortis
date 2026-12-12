package com.fortis.usage;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Upgrade populated pre-voice, deployed V18, and intermediate usage databases without editing old migrations. */
class UsageUpgradeMigrationTest {
    @ParameterizedTest @ValueSource(ints={13,15,16,18})
    void upgradesExistingDataAndAllowsSeveralAppsForOneSubscription(int baseline) {
        try(var postgres=new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            var source=new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
            Flyway.configure().dataSource(source).locations("classpath:db/migration").target(Integer.toString(baseline)).load().migrate();
            var jdbc=JdbcClient.create(source);
            UUID user=jdbc.sql("INSERT INTO users(identity_ref) VALUES ('upgrade-fixture') RETURNING id").query(UUID.class).single();
            UUID merchant=jdbc.sql("INSERT INTO merchants(normalized_name) VALUES ('Upgrade fixture') RETURNING id").query(UUID.class).single();
            UUID device=jdbc.sql("INSERT INTO devices(user_id,platform) VALUES (:u,'ANDROID') RETURNING id").param("u",user).query(UUID.class).single();
            UUID subscription=jdbc.sql("INSERT INTO subscriptions(user_id,merchant_id) VALUES (:u,:m) RETURNING id")
                    .param("u",user).param("m",merchant).query(UUID.class).single();
            jdbc.sql("INSERT INTO consents(user_id,source_type,purpose,policy_version) VALUES (:u,'ANDROID_USAGE','USAGE_MONITORING','consent-v1-draft')").param("u",user).update();
            UUID chat=jdbc.sql("INSERT INTO chat_sessions(user_id) VALUES (:u) RETURNING id").param("u",user).query(UUID.class).single();
            jdbc.sql("""
                    INSERT INTO usage_daily(user_id,device_id,merchant_id,day,observed_seconds,coverage)
                    VALUES (:u,:d,:m,DATE '2026-12-01',NULL,'UNKNOWN'),(:u,:d,:m,DATE '2026-12-02',0,'PARTIAL')
                    """).param("u",user).param("d",device).param("m",merchant).update();
            if(baseline>=15) select(jdbc,user,device,subscription,"com.upgrade.first");
            Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
            Flyway.configure().dataSource(source).locations("classpath:db/migration").load().validate();
            assertThat(jdbc.sql("SELECT script FROM flyway_schema_history WHERE version IN ('16','17') ORDER BY version")
                    .query(String.class).list()).containsExactly("V16__multiple_apps_per_subscription.sql", "V17__outlook_connection.sql");
            assertThat(jdbc.sql("SELECT count(*) FROM information_schema.columns WHERE table_name='oauth_states' AND column_name='oidc_nonce'")
                    .query(Integer.class).single()).isEqualTo(1);
            if(baseline==13) select(jdbc,user,device,subscription,"com.upgrade.first");
            select(jdbc,user,device,subscription,"com.upgrade.second");
            var rows=jdbc.sql("SELECT observed_seconds FROM usage_daily WHERE user_id=:u ORDER BY day").param("u",user).query().listOfRows();
            assertThat(rows).hasSize(2);assertThat(rows.getFirst().get("observed_seconds")).isNull();
            assertThat(rows.get(1).get("observed_seconds")).isEqualTo(0);
            assertThat(jdbc.sql("SELECT count(*) FROM device_usage_apps WHERE user_id=:u AND subscription_id=:s")
                    .param("u",user).param("s",subscription).query(Integer.class).single()).isEqualTo(2);
            assertThat(jdbc.sql("SELECT count(*) FROM chat_sessions WHERE user_id=:u AND id=:c")
                    .param("u",user).param("c",chat).query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("SELECT count(*) FROM consents WHERE user_id=:u").param("u",user).query(Integer.class).single()).isEqualTo(1);
            assertThat(jdbc.sql("SELECT usage_token_hash FROM devices WHERE id=:d").param("d",device).query().singleRow().get("usage_token_hash")).isNull();
        }
    }
    private static void select(JdbcClient jdbc,UUID user,UUID device,UUID subscription,String service) {
        jdbc.sql("INSERT INTO device_usage_apps(user_id,device_id,service_id,subscription_id) VALUES (:u,:d,:service,:s)")
                .param("u",user).param("d",device).param("service",service).param("s",subscription).update();
    }
}
