package com.fortis.chat;

/** One step of the Chatbot Agent (Python, Groq). Replaced by a mock in tests. */
public interface ChatClient {

    /** @throws ChatUnavailableException if the agent could not answer now (down, timeout, bad answer) */
    ChatStepResponse step(ChatStepRequest request);
}
