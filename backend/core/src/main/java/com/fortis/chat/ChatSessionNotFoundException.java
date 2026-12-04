package com.fortis.chat;

/** 404 — no such conversation for this user (another user's id also gives 404), or it expired. */
public class ChatSessionNotFoundException extends RuntimeException {

    public ChatSessionNotFoundException() {
        super("No such chat session.");
    }
}
