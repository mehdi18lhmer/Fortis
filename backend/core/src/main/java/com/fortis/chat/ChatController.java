package com.fortis.chat;

import jakarta.validation.Valid;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * POST /v1/chat/messages (ARCHITECTURE.md §11.1): ask the chatbot about your subscriptions.
 *
 * 200 with the answer (also when it is the fallback: `fallback: true`); 400 if the message is empty or
 * too long; 404 if the session is not yours or expired; 429 after too many questions in an hour.
 *
 * GET /v1/chat/sessions/latest: the latest conversation, to show again (ADR 0009); empty if there is none.
 * DELETE /v1/chat/sessions/{id}: deletes that conversation now ("New chat"); 204, or 404 if it is not yours.
 */
@RestController
public class ChatController {

    private final ChatService chat;
    private final CurrentUser currentUser;

    public ChatController(ChatService chat, CurrentUser currentUser) {
        this.chat = chat;
        this.currentUser = currentUser;
    }

    @PostMapping("/v1/chat/messages")
    public ChatReply ask(@Valid @RequestBody ChatRequest request) {
        return chat.ask(currentUser.id(), request);
    }

    @GetMapping("/v1/chat/sessions/latest")
    public ChatHistory latest() {
        return chat.latest(currentUser.id());
    }

    @DeleteMapping("/v1/chat/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
        chat.delete(currentUser.id(), id);
    }
}
