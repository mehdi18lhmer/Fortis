package com.fortis.connections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fortis.support.IntegrationTest;
import com.fortis.support.TestUsers;

@IntegrationTest
class TokenKeyRotationIntegrationTest {

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private EncryptedTokenVault vault;

    private UUID user;

    @DynamicPropertySource
    static void tokenEncryptionKeys(DynamicPropertyRegistry registry) {
        registry.add("fortis.tokens.encryption-key", () -> "");
        registry.add("fortis.tokens.keyring", () -> "v1=" + key(0) + ";v2=" + key(32));
        registry.add("fortis.tokens.active-key-version", () -> "v2");
    }

    @Test
    void rotationReencryptsSecretsUpdatesConnectionReferencesAndCanBeRerun() {
        user = TestUsers.create(jdbc);
        EncryptedTokenVault oldVault = new EncryptedTokenVault(jdbc, key(0), "", "v1");
        String oldReference = oldVault.store(user, "synthetic-refresh-token-a");
        String secondReference = oldVault.store(user, "synthetic-refresh-token-b");
        jdbc.sql("""
                        INSERT INTO connections (user_id, provider, status, scopes, encrypted_token_ref)
                        VALUES (:user, 'GMAIL', 'ACTIVE', '[]'::jsonb, :ref)
                        """)
                .param("user", user).param("ref", oldReference).update();
        assertThat(jdbc.sql("SELECT encrypted_token_ref FROM connections WHERE user_id = :user")
                        .param("user", user).query(String.class).single()).isEqualTo(oldReference);

        assertThat(vault.rotateBatch(1)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :user AND key_version = 'v2'")
                        .param("user", user).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM connection_secrets WHERE user_id = :user AND key_version = 'v1'")
                        .param("user", user).query(Integer.class).single()).isEqualTo(1);

        assertThat(vault.rotateBatch(1)).isEqualTo(1);

        String newReference = jdbc.sql("SELECT encrypted_token_ref FROM connections WHERE user_id = :user")
                .param("user", user).query(String.class).single();
        assertThat(newReference).startsWith("vault:v2:");
        assertThat(vault.read(user, oldReference)).contains("synthetic-refresh-token-a");
        assertThat(vault.read(user, newReference)).contains("synthetic-refresh-token-a");
        assertThat(vault.read(user, secondReference)).contains("synthetic-refresh-token-b");
        assertThat(vault.rotateBatch(1)).isZero();
    }

    @Test
    void rotationFailsExplicitlyAndLeavesTheSecretUnchangedWhenAnOldKeyIsMissing() {
        user = TestUsers.create(jdbc);
        EncryptedTokenVault oldVault = new EncryptedTokenVault(jdbc, key(0), "", "v1");
        String reference = oldVault.store(user, "synthetic-refresh-token");
        EncryptedTokenVault missingOldKeyVault = new EncryptedTokenVault(jdbc, "", "v2=" + key(32), "v2");

        assertThatThrownBy(() -> missingOldKeyVault.rotateBatch(1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Missing token encryption key version: v1");

        assertThat(jdbc.sql("SELECT key_version FROM connection_secrets WHERE user_id = :user")
                .param("user", user).query(String.class).single()).isEqualTo("v1");
        assertThat(oldVault.read(user, reference)).contains("synthetic-refresh-token");
    }

    @AfterEach
    void cleanUp() {
        if (user != null) {
            jdbc.sql("DELETE FROM users WHERE id = :user").param("user", user).update();
        }
    }

    private static String key(int firstByte) {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) (firstByte + i);
        }
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }
}
