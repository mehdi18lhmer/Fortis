package com.fortis.notifications;

import java.util.Map;

public interface PushGateway {
    void send(String token, String title, String body, Map<String, Object> data);
}
