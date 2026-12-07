package com.fortis.voice;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Vapi's "custom LLM" endpoint (ADR 0010). During a voice call, Vapi sends each spoken question here, as an
 * OpenAI chat-completions request, and speaks what comes back.
 *
 * Not a user endpoint: it has its own security chain (VoiceSecurityConfig) and checks two things itself:
 *   1. the request is from Vapi: {@code Authorization: Bearer <VAPI_CUSTOM_LLM_SECRET>} (else 401);
 *   2. the call is a user's: the one-call voice token in the assistant metadata (else a fixed spoken refusal).
 *
 * The answer is a stream of OpenAI {@code chat.completion.chunk} events (Server-Sent Events), ending with
 * {@code data: [DONE]}. "One moment." goes out first, so Vapi starts speaking while Fori works.
 *
 * Vapi adds /chat/completions to the configured URL; the bare path is accepted too.
 */
@RestController
public class VapiController {

    private static final Logger log = LoggerFactory.getLogger(VapiController.class);
    static final String MODEL = "fori";

    private final VoiceService voice;
    private final JsonMapper json;

    public VapiController(VoiceService voice, JsonMapper json) {
        this.voice = voice;
        this.json = json;
    }

    @PostMapping(path = {"/v1/voice/vapi/chat/completions", "/v1/voice/vapi"})
    public ResponseEntity<StreamingResponseBody> completions(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody(required = false) JsonNode body) {
        if (!voice.isVapi(authorization)) {
            log.warn("voice: refused a request without the Vapi secret");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        VoiceService.Prepared prepared = voice.prepare(VapiRequest.from(body == null ? json.createObjectNode() : body));
        String id = "chatcmpl-" + UUID.randomUUID();
        StreamingResponseBody stream = out -> {
            switch (prepared) {
                case VoiceService.Say say -> {
                    chunk(out, id, say.text());
                }
                case VoiceService.Ask ask -> {
                    chunk(out, id, voice.oneMoment(ask) + " ");
                    String answer;
                    try {
                        answer = voice.answer(ask);
                    } catch (RuntimeException e) {
                        // Never leave the caller in silence: say the fixed line (the chat already logged a code).
                        log.warn("voice: answer failed: {}", e.getClass().getSimpleName());
                        answer = VoiceLines.in(VoiceLines.CANNOT_ANSWER, ask.language());
                    }
                    chunk(out, id, answer);
                }
            }
            finish(out, id);
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .body(stream);
    }

    private void chunk(OutputStream out, String id, String content) throws IOException {
        Map<String, Object> delta = new LinkedHashMap<>();
        delta.put("role", "assistant");
        delta.put("content", content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", null);
        event(out, id, choice);
    }

    private void finish(OutputStream out, String id) throws IOException {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", Map.of());
        choice.put("finish_reason", "stop");
        event(out, id, choice);
        out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void event(OutputStream out, String id, Map<String, Object> choice) throws IOException {
        Map<String, Object> chunk = new LinkedHashMap<>();
        chunk.put("id", id);
        chunk.put("object", "chat.completion.chunk");
        chunk.put("created", System.currentTimeMillis() / 1000);
        chunk.put("model", MODEL);
        chunk.put("choices", List.of(choice));
        out.write(("data: " + json.writeValueAsString(chunk) + "\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
