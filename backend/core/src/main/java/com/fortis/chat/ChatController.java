package com.fortis.chat;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fortis.common.security.CurrentUser;

/**
 * POST /v1/chat/messages (ARCHITECTURE.md §11.1): ask the chatbot about your subscriptions.
 *
 * 200 with the answer (also when it is the fallback: `fallback: true`); 400 if the message is empty or
 * too long; 404 if the session is not yours or expired; 429 after too many questions in an hour.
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
}
