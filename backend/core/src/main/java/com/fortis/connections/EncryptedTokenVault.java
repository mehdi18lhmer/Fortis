package com.fortis.connections;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * AES-256-GCM TokenVault (ADR 0006): ciphertext in connection_secrets, keys outside the database.
 * A database dump alone reveals no token. The user id and secret id are bound into the authenticated
 * data, so a ciphertext copied to another user's row (or another row) does not decrypt.
 *
 * Without a valid key the vault is not ready and Gmail cannot be connected (nothing is stored in clear).
 */
@Component
public class EncryptedTokenVault implements TokenVault {

    private static final Pattern VERSION_FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final RowMapper<SecretRow> SECRET_ROW_MAPPER = (rs, rowNum) -> new SecretRow(
            rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class), rs.getString("key_version"),
            rs.getBytes("nonce"), rs.getBytes("ciphertext"));

    private final JdbcClient jdbc;
    private final Map<String, SecretKeySpec> keys;
    private final String activeKeyVersion;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public EncryptedTokenVault(
            JdbcClient jdbc,
            @Value("${fortis.tokens.encryption-key:}") String base64Key,
            @Value("${fortis.tokens.keyring:}") String keyring,
            @Value("${fortis.tokens.active-key-version:v1}") String activeKeyVersion) {
        this.jdbc = jdbc;
        if (!VERSION_FORMAT.matcher(activeKeyVersion).matches()) {
            throw new IllegalArgumentException("Invalid active token encryption key version");
        }
        this.activeKeyVersion = activeKeyVersion;
        this.keys = parseKeyring(base64Key, keyring);
    }

    private static SecretKeySpec parse(String base64Key) {
        try {
            byte[] bytes = Base64.getDecoder().decode(base64Key.strip());
            return bytes.length == 32 ? new SecretKeySpec(bytes, "AES") : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Map<String, SecretKeySpec> parseKeyring(String legacyKey, String keyring) {
        Map<String, SecretKeySpec> parsed = new HashMap<>();
        if (keyring == null || keyring.isBlank()) {
            SecretKeySpec legacy = parse(legacyKey);
            if (legacy != null) {
                parsed.put("v1", legacy);
            }
            return Map.copyOf(parsed);
        }

        for (String entry : keyring.split(";", -1)) {
            int separator = entry.indexOf('=');
            if (separator <= 0 || separator == entry.length() - 1) {
                throw new IllegalArgumentException("Invalid token encryption keyring entry");
            }
            String version = entry.substring(0, separator).strip();
            SecretKeySpec key = parse(entry.substring(separator + 1));
            if (!VERSION_FORMAT.matcher(version).matches() || key == null || parsed.putIfAbsent(version, key) != null) {
                throw new IllegalArgumentException("Invalid token encryption keyring entry");
            }
        }
        return Map.copyOf(parsed);
    }

    @Override
    public boolean ready() {
        return keys.containsKey(activeKeyVersion);
    }

    @Override
    public String store(UUID userId, String secret) {
        SecretKeySpec key = keys.get(activeKeyVersion);
        if (key == null) {
            throw new IllegalStateException("Token encryption key not configured");
        }
        UUID id = UUID.randomUUID();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, key, nonce, aad(userId, id), secret.getBytes(StandardCharsets.UTF_8));
        jdbc.sql("""
                        INSERT INTO connection_secrets (id, user_id, key_version, nonce, ciphertext)
                        VALUES (:id, :u, :v, :n, :c)""")
                .param("id", id).param("u", userId).param("v", activeKeyVersion).param("n", nonce).param("c", ciphertext)
                .update();
        return reference(activeKeyVersion, id);
    }

    @Override
    public Optional<String> read(UUID userId, String reference) {
        Optional<UUID> id = idOf(reference);
        if (id.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT key_version, nonce, ciphertext FROM connection_secrets WHERE id = :id AND user_id = :u")
                .param("id", id.get()).param("u", userId)
                .query((rs, n) -> new SecretRow(id.get(), userId, rs.getString("key_version"),
                        rs.getBytes("nonce"), rs.getBytes("ciphertext")))
                .optional()
                .flatMap(row -> {
                    SecretKeySpec key = keys.get(row.keyVersion());
                    if (key == null) {
                        return Optional.empty();
                    }
                    try {
                        byte[] plaintext = crypt(Cipher.DECRYPT_MODE, key, row.nonce(), aad(userId, id.get()), row.ciphertext());
                        try {
                            return Optional.of(new String(plaintext, StandardCharsets.UTF_8));
                        } finally {
                            Arrays.fill(plaintext, (byte) 0);
                        }
                    } catch (IllegalStateException e) {
                        return Optional.empty(); // tampered, or encrypted with another key
                    }
                });
    }

    @Override
    public void delete(UUID userId, String reference) {
        idOf(reference).ifPresent(id -> jdbc.sql("DELETE FROM connection_secrets WHERE id = :id AND user_id = :u")
                .param("id", id).param("u", userId).update());
    }

    /**
     * Re-encrypts one bounded batch. Each successful batch commits independently so an interrupted
     * operator run can resume by selecting rows that still use a non-active version.
     */
    @Transactional
    public int rotateBatch(int batchSize) {
        SecretKeySpec activeKey = keys.get(activeKeyVersion);
        if (activeKey == null) {
            throw new IllegalStateException("Active token encryption key not configured");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("Token rotation batch size must be positive");
        }

        var rows = jdbc.sql("""
                        SELECT id, user_id, key_version, nonce, ciphertext
                          FROM connection_secrets
                         WHERE key_version <> :active
                         ORDER BY created_at, id
                         LIMIT :limit
                         FOR UPDATE SKIP LOCKED
                        """)
                .param("active", activeKeyVersion).param("limit", batchSize)
                .query(SECRET_ROW_MAPPER).list();

        for (SecretRow row : rows) {
            SecretKeySpec oldKey = keys.get(row.keyVersion());
            if (oldKey == null) {
                throw new IllegalStateException("Missing token encryption key version: " + row.keyVersion());
            }
            byte[] plaintext = crypt(Cipher.DECRYPT_MODE, oldKey, row.nonce(), aad(row.userId(), row.id()), row.ciphertext());
            byte[] nonce;
            byte[] ciphertext;
            try {
                nonce = new byte[NONCE_BYTES];
                random.nextBytes(nonce);
                ciphertext = crypt(Cipher.ENCRYPT_MODE, activeKey, nonce, aad(row.userId(), row.id()), plaintext);
            } finally {
                Arrays.fill(plaintext, (byte) 0);
            }
            int updated = jdbc.sql("""
                            UPDATE connection_secrets
                               SET key_version = :active, nonce = :nonce, ciphertext = :ciphertext
                             WHERE id = :id AND key_version = :old
                            """)
                    .param("active", activeKeyVersion).param("nonce", nonce).param("ciphertext", ciphertext)
                    .param("id", row.id()).param("old", row.keyVersion()).update();
            if (updated != 1) {
                throw new IllegalStateException("Token secret changed during key rotation");
            }
            jdbc.sql("""
                            UPDATE connections
                               SET encrypted_token_ref = :new_ref
                             WHERE encrypted_token_ref = :old_ref
                            """)
                    .param("new_ref", reference(activeKeyVersion, row.id()))
                    .param("old_ref", reference(row.keyVersion(), row.id()))
                    .update();
        }
        return rows.size();
    }

    private static Optional<UUID> idOf(String reference) {
        if (reference == null || !reference.startsWith("vault:")) {
            return Optional.empty();
        }
        try {
            String[] parts = reference.split(":", -1);
            if (parts.length != 3 || !VERSION_FORMAT.matcher(parts[1]).matches()) {
                return Optional.empty();
            }
            return Optional.of(UUID.fromString(parts[2]));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String reference(String version, UUID id) {
        return "vault:" + version + ":" + id;
    }

    private static byte[] aad(UUID userId, UUID id) {
        return ByteBuffer.allocate(32)
                .putLong(userId.getMostSignificantBits()).putLong(userId.getLeastSignificantBits())
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                .array();
    }

    private static byte[] crypt(int mode, SecretKeySpec key, byte[] nonce, byte[] aad, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Token encryption failed", e);
        }
    }

    private record SecretRow(UUID id, UUID userId, String keyVersion, byte[] nonce, byte[] ciphertext) {}
}
