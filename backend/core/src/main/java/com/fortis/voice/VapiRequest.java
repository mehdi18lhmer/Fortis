package com.fortis.voice;

import tools.jackson.databind.JsonNode;

/**
 * What Fortis takes from Vapi's custom-LLM request (OpenAI chat-completions shape, ADR 0010), and nothing else.
 *
 * @param voiceToken the one-call token the app put in the assistant metadata; null if missing
 * @param vapiCallId Vapi's call id; null if missing
 * @param question   the LAST user message only. Earlier turns come from Fortis's own stored conversation,
 *                   never from Vapi's transcript, so nobody can slip in a fake earlier "assistant" answer.
 */
record VapiRequest(String voiceToken, String vapiCallId, String question) {

    static final String TOKEN_FIELD = "fortisVoiceToken";

    static VapiRequest from(JsonNode body) {
        return new VapiRequest(token(body), text(body.path("call").path("id")), lastUserMessage(body.path("messages")));
    }

    /**
     * Vapi sends the assistant metadata as {@code metadata} (metadataSendMode "variable", the default). The
     * other places are fallbacks in case a Vapi version moves the call overrides.
     */
    private static String token(JsonNode body) {
        JsonNode overrides = body.path("call").path("assistantOverrides");
        for (JsonNode place : new JsonNode[] {body.path("metadata"), overrides.path("metadata"),
                overrides.path("variableValues"), body.path("assistant").path("metadata")}) {
            String token = text(place.path(TOKEN_FIELD));
            if (token != null) {
                return token;
            }
        }
        return null;
    }

    private static String lastUserMessage(JsonNode messages) {
        if (!messages.isArray()) {
            return null;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            JsonNode message = messages.get(i);
            if ("user".equals(text(message.path("role")))) {
                return content(message.path("content"));
            }
        }
        return null;
    }

    /** A message's text: a plain string, or the text parts of an OpenAI content array. */
    private static String content(JsonNode content) {
        if (content.isArray()) {
            StringBuilder text = new StringBuilder();
            for (JsonNode part : content) {
                String piece = "text".equals(text(part.path("type"))) ? text(part.path("text")) : null;
                if (piece != null) {
                    text.append(text.isEmpty() ? "" : " ").append(piece);
                }
            }
            return text.isEmpty() ? null : text.toString();
        }
        return text(content);
    }

    private static String text(JsonNode node) {
        if (node == null || !node.isString()) {
            return null;
        }
        String value = node.asString().strip();
        return value.isEmpty() ? null : value;
    }
}
