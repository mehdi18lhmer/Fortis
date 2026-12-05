package com.fortis.research;

/** 429: the user started too many new price checks in the last hour (each one costs model and search calls). */
public class PriceCheckRateLimitedException extends RuntimeException {
    public PriceCheckRateLimitedException() {
        super("Too many price checks. Try again later.");
    }
}
