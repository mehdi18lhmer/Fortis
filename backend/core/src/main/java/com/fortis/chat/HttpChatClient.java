package com.fortis.chat;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fortis.common.ai.AiServiceException;
import com.fortis.common.ai.AiServiceHttp;

/** POST /v1/chat/respond on the private AI service, with the service token. */
@Component
public class HttpChatClient implements ChatClient {

    private final AiServiceHttp http;

    public HttpChatClient(
            @Value("${fortis.ai.base-url}") String baseUrl,
            @Value("${fortis.ai.service-token:}") String serviceToken,
            @Value("${fortis.chat.step-timeout:PT20S}") Duration timeout) {
        this.http = new AiServiceHttp(baseUrl, serviceToken, timeout);
    }

    @Override
    public ChatStepResponse step(ChatStepRequest request) {
        ChatStepResponse response;
        try {
            response = http.post("/v1/chat/respond", request, ChatStepResponse.class);
        } catch (AiServiceException e) {
            throw new ChatUnavailableException(e.code(), e);
        }
        if (response.status() == null
                || !ChatStepRequest.SCHEMA_VERSION.equals(response.schemaVersion())
                || !request.requestId().equals(response.requestId())) {
            throw new ChatUnavailableException("AI_BAD_RESPONSE"); // never trust an answer we cannot match
        }
        return response;
    }
}
