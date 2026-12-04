package com.fortis.chat;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

/** The answer of POST /v1/chat/respond: tool calls to run, a checked answer, or a refusal. */
public record ChatStepResponse(
        @JsonProperty("schema_version") String schemaVersion,
        @JsonProperty("request_id") String requestId,
        @JsonProperty("status") String status,
        @JsonProperty("tool_calls") List<ChatStepRequest.ToolCall> toolCalls,
        @JsonProperty("answer") String answer,
        @JsonProperty("rejection_reason") String rejectionReason,
        @JsonProperty("agent") Agent agent) {

    public static final String TOOL_CALLS = "TOOL_CALLS";
    public static final String ANSWER = "ANSWER";
    public static final String REJECTED = "REJECTED";

    /** Which model and prompt produced the step, for the agent_runs audit row. */
    public record Agent(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("prompt_version") String promptVersion,
            @JsonProperty("agent_version") String agentVersion,
            @JsonProperty("latency_ms") Integer latencyMs) {
    }
}
