package com.fortis.chat;

/** 429 — the user sent too many questions in the last hour. Each question can cost several AI calls. */
public class ChatRateLimitedException extends RuntimeException {

    public ChatRateLimitedException() {
        super("Too many chat messages. Try again later.");
    }
}
