package com.fortis.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.fortis.support.IntegrationTest;

@IntegrationTest
class EmailAndTimestampIntegrationTest {
    @Autowired JdbcClient jdbc;
    @Autowired UserRepository users;

    @Test
    void emailIsNormalizedAndCaseInsensitiveLookupFindsOneAccount() {
        UUID first = UUID.randomUUID();
        jdbc.sql("INSERT INTO users(id,email) VALUES (:id,:email)")
                .param("id", first).param("email", "  User@Example.test ").update();
        assertThat(jdbc.sql("SELECT email FROM users WHERE id=:id").param("id", first).query(String.class).single())
                .isEqualTo("user@example.test");
        assertThat(users.findIdByEmail("USER@EXAMPLE.TEST")).contains(first);
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO users(email) VALUES (:email)")
                .param("email", "USER@example.test").update()).isInstanceOf(RuntimeException.class);
    }

    @Test
    void databaseMaintainsUpdatedAtOnlyWhenBusinessColumnsChange() throws InterruptedException {
        UUID user = UUID.randomUUID();
        jdbc.sql("INSERT INTO users(id,identity_ref) VALUES (:id,:ref)").param("id", user)
                .param("ref", "timestamp-test-" + user).update();
        UUID merchant = jdbc.sql("INSERT INTO merchants(normalized_name) VALUES (:name) RETURNING id")
                .param("name", "Timestamp " + user).query(UUID.class).single();
        UUID subscription = jdbc.sql("INSERT INTO subscriptions(user_id,merchant_id,plan) VALUES (:u,:m,'old') RETURNING id")
                .param("u", user).param("m", merchant).query(UUID.class).single();
        var before = jdbc.sql("SELECT updated_at FROM subscriptions WHERE id=:id").param("id", subscription)
                .query(java.time.OffsetDateTime.class).single();
        Thread.sleep(2);
        jdbc.sql("UPDATE subscriptions SET plan='new' WHERE id=:id").param("id", subscription).update();
        var after = jdbc.sql("SELECT updated_at FROM subscriptions WHERE id=:id").param("id", subscription)
                .query(java.time.OffsetDateTime.class).single();
        assertThat(after).isAfter(before);
        jdbc.sql("UPDATE subscriptions SET plan='new', updated_at=now() WHERE id=:id").param("id", subscription).update();
        var noOp = jdbc.sql("SELECT updated_at FROM subscriptions WHERE id=:id").param("id", subscription)
                .query(java.time.OffsetDateTime.class).single();
        assertThat(noOp).isEqualTo(after);
    }
}
