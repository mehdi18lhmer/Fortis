package com.fortis.recommendations;

/**
 * 404 — no such recommendation FOR THIS USER, or one the user was never shown (a DRAFT). Another
 * user's id also gives 404.
 */
public class RecommendationNotFoundException extends RuntimeException {

    public RecommendationNotFoundException() {
        super("No such recommendation.");
    }
}
