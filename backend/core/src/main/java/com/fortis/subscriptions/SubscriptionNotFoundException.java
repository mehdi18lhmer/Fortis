package com.fortis.subscriptions;

/**
 * 404 — no such subscription FOR THIS USER. Another user's id also gives 404 (not 403), so an id
 * that exists for someone else is indistinguishable from one that does not exist.
 */
public class SubscriptionNotFoundException extends RuntimeException {

    public SubscriptionNotFoundException() {
        super("No such subscription.");
    }
}
