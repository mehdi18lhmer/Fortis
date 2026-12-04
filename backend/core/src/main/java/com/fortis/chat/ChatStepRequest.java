package com.fortis.chat;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * The body of POST /v1/chat/respond on the private AI service (ARCHITECTURE.md §8.5, §11.2).
 * It carries NO user id: the AI only sees the conversation and the facts Spring Boot chose to give it.
 */
public record ChatStepRequest(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("messages") List<Message> messages,
        @JsonProperty("tool_rounds") List<ToolRound> toolRounds,
        @JsonProperty("allowed_tools") List<String> allowedTools) {

    public static final String SCHEMA_VERSION = "ai-api-v1";

    /** @param role "user" or "assistant" */
    public record Message(@JsonProperty("role") String role, @JsonProperty("content") String content) {
    }

    public record ToolCall(
            @JsonProperty("id") String id,
            @JsonProperty("name") String name,
            @JsonProperty("arguments") Map<String, Object> arguments) {
    }

    public record ToolResult(
            @JsonProperty("call_id") String callId,
            @JsonProperty("name") String name,
            @JsonProperty("content") Map<String, Object> content) {
    }

    public record ToolRound(@JsonProperty("calls") List<ToolCall> calls,
            @JsonProperty("results") List<ToolResult> results) {
    }
}
