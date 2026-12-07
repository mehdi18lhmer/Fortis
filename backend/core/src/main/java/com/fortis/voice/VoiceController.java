package com.fortis.voice;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * POST /v1/voice/calls (ADR 0010): the logged-in app asks to talk to Fori in a Vapi call.
 *
 * 201 with a one-call voice token; 400 for a bad body; 403 without the VOICE / CHAT consent; 404 if the
 * conversation is not yours or expired; 429 after too many calls in an hour; 503 if voice is off.
 */
@RestController
public class VoiceController {

    private final VoiceService voice;
    private final CurrentUser currentUser;

    public VoiceController(VoiceService voice, CurrentUser currentUser) {
        this.voice = voice;
        this.currentUser = currentUser;
    }

    @PostMapping("/v1/voice/calls")
    @ResponseStatus(HttpStatus.CREATED)
    public VoiceCallStarted start(@Valid @RequestBody VoiceCallRequest request) {
        return voice.start(currentUser.id(), request);
    }
}
