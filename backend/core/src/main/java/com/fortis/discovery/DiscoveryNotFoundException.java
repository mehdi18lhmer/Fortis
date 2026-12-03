package com.fortis.discovery;

/**
 * 404 — no such discovery FOR THIS USER.
 *
 * Another user's candidate id also gives 404, not 403: answering "forbidden" would confirm that
 * the id exists, which is already a small leak.
 */
public class DiscoveryNotFoundException extends RuntimeException {

    public DiscoveryNotFoundException() {
        super("No such discovery.");
    }
}
