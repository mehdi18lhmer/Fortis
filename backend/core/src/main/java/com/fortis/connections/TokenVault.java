package com.fortis.connections;

import java.util.Optional;
import java.util.UUID;

/**
 * Where OAuth refresh tokens live (ARCHITECTURE.md §3.1 "the token itself lives in secret storage";
 * ADR 0006). connections.encrypted_token_ref holds only the reference this vault returns.
 *
 * Every method is scoped to the owner: a reference of another user reads nothing.
 */
public interface TokenVault {

    /** True when the vault can encrypt (its key is configured). */
    boolean ready();

    /** Stores a secret for this user; returns a versioned reference ("vault:<version>:<id>"). */
    String store(UUID userId, String secret);

    /** The secret, or empty when the reference is unknown, another user's, or cannot be decrypted. */
    Optional<String> read(UUID userId, String reference);

    /** Deletes the secret (repeat = no change). */
    void delete(UUID userId, String reference);
}
