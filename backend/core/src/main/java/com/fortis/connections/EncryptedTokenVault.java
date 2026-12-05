package com.fortis.connections;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * V1 TokenVault (ADR 0006): AES-256-GCM, the ciphertext in connection_secrets, the KEY outside the
 * database (FORTIS_TOKEN_ENCRYPTION_KEY: 32 random bytes, base64). A database dump alone reveals no
 * token. The user id and secret id are bound into the authenticated data, so a ciphertext copied to
 * another user's row (or another row) does not decrypt.
 *
 * Without a valid key the vault is not ready and Gmail cannot be connected (nothing is stored in clear).
 */
@Component
public class EncryptedTokenVault implements TokenVault {

    static final String KEY_VERSION = "v1";
    private static final String PREFIX = "vault:" + KEY_VERSION + ":";
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final JdbcClient jdbc;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public EncryptedTokenVault(JdbcClient jdbc, @Value("${fortis.tokens.encryption-key:}") String base64Key) {
        this.jdbc = jdbc;
        this.key = parse(base64Key);
    }

    private static SecretKeySpec parse(String base64Key) {
        try {
            byte[] bytes = Base64.getDecoder().decode(base64Key.strip());
            return bytes.length == 32 ? new SecretKeySpec(bytes, "AES") : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public boolean ready() {
        return key != null;
    }

    @Override
    public String store(UUID userId, String secret) {
        if (key == null) {
            throw new IllegalStateException("Token encryption key not configured");
        }
        UUID id = UUID.randomUUID();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext = crypt(Cipher.ENCRYPT_MODE, nonce, aad(userId, id), secret.getBytes(StandardCharsets.UTF_8));
        jdbc.sql("""
                        INSERT INTO connection_secrets (id, user_id, key_version, nonce, ciphertext)
                        VALUES (:id, :u, :v, :n, :c)""")
                .param("id", id).param("u", userId).param("v", KEY_VERSION).param("n", nonce).param("c", ciphertext)
                .update();
        return PREFIX + id;
    }

    @Override
    public Optional<String> read(UUID userId, String reference) {
        Optional<UUID> id = idOf(reference);
        if (id.isEmpty() || key == null) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT nonce, ciphertext FROM connection_secrets WHERE id = :id AND user_id = :u AND key_version = :v")
                .param("id", id.get()).param("u", userId).param("v", KEY_VERSION)
                .query((rs, n) -> new byte[][] {rs.getBytes("nonce"), rs.getBytes("ciphertext")})
                .optional()
                .flatMap(row -> {
                    try {
                        return Optional.of(new String(crypt(Cipher.DECRYPT_MODE, row[0], aad(userId, id.get()), row[1]),
                                StandardCharsets.UTF_8));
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

    private static Optional<UUID> idOf(String reference) {
        if (reference == null || !reference.startsWith(PREFIX)) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(PREFIX.length())));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static byte[] aad(UUID userId, UUID id) {
        return ByteBuffer.allocate(32)
                .putLong(userId.getMostSignificantBits()).putLong(userId.getLeastSignificantBits())
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
                .array();
    }

    private byte[] crypt(int mode, byte[] nonce, byte[] aad, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Token encryption failed", e);
        }
    }
}
