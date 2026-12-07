package com.fortis.research;

/** 429: the user started too many new news checks in the last hour (each one costs model and search calls). */
public class NewsCheckRateLimitedException extends RuntimeException {
    public NewsCheckRateLimitedException() {
        super("Too many news checks. Try again later.");
    }
}
