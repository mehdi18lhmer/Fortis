package com.fortis.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.fortis.common.outbox.JdbcOutbox;
import com.fortis.common.outbox.OutboxEvent;
import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

@IntegrationTest
class PrivacyDeletionIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JdbcOutbox outbox;

    @Test
    void deletesOnlyAuthenticatedAccountAndOwnedOutboxAndIsIdempotent() throws Exception {
        UUID owner = TestUsers.create(jdbc);
        UUID other = TestUsers.create(jdbc);
        outbox.add(new OutboxEvent.New("delete-owner:" + owner, "TEST", owner,
                Map.of("userId", owner.toString()), owner));
        outbox.add(new OutboxEvent.New("keep-other:" + other, "TEST", other,
                Map.of("userId", other.toString()), other));

        mvc.perform(delete("/v1/me").with(TestUsers.as(owner))).andExpect(status().isNoContent());
        mvc.perform(delete("/v1/me").with(TestUsers.as(owner))).andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE id=:id").param("id", owner).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key=:key")
                .param("key", "delete-owner:" + owner).query(Integer.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM users WHERE id=:id").param("id", other).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox_events WHERE idempotency_key=:key")
                .param("key", "keep-other:" + other).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void bothDeletionContractsRequireAuthenticationAndLegacyPostRemainsAvailable() throws Exception {
        mvc.perform(delete("/v1/me")).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/privacy/delete-request")).andExpect(status().isUnauthorized());
        UUID user = TestUsers.create(jdbc);
        mvc.perform(post("/v1/privacy/delete-request").with(TestUsers.as(user))).andExpect(status().isBadRequest());
    }
}
