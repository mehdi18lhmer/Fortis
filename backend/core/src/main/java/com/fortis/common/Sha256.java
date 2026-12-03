package com.fortis.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 "fingerprint" of a text, as 64 lowercase hex characters.
 *
 * Why we need it: the evidence table stores content_sha256 so the backend can tell a RETRY
 * (same key, same text => same fingerprint) from a CONFLICT (same key, different text) WITHOUT
 * reading the raw receipt back. The raw text lives in evidence_texts and may already be deleted
 * by the retention rule; the fingerprint stays.
 *
 * A fingerprint is one-way: you cannot get the text back from it.
 */
public final class Sha256 {

    private Sha256() {
        // only static methods: nobody should create a Sha256 object
    }

    public static String hex(String text) {
        try {
            // A new MessageDigest each time: MessageDigest objects are NOT safe to share between threads.
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // Every Java runtime must support SHA-256, so this cannot happen in practice.
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
