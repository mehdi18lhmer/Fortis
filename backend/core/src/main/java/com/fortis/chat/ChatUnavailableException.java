package com.fortis.chat;

/** The Chatbot Agent gave no usable step. {@link #code()} is short and safe to store (never message text). */
public class ChatUnavailableException extends RuntimeException {

    private final String code;

    public ChatUnavailableException(String code, Throwable cause) {
        super("Chat agent unavailable: " + code, cause);
        this.code = code;
    }

    public ChatUnavailableException(String code) {
        this(code, null);
    }

    public String code() {
        return code;
    }
}
