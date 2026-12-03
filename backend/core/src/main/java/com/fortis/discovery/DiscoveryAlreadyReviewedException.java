package com.fortis.discovery;

/** 409 — the user already confirmed, corrected or rejected this discovery (e.g. a double tap). */
public class DiscoveryAlreadyReviewedException extends RuntimeException {

    public DiscoveryAlreadyReviewedException() {
        super("This discovery was already reviewed.");
    }
}
