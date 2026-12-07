package com.fortis.notifications;

import java.util.List;
import java.util.Map;
import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class ExpoPushGateway implements PushGateway {

    private final RestClient client;

    public ExpoPushGateway(RestClient.Builder builder,
            @Value("${fortis.notifications.expo.endpoint:https://exp.host/--/api/v2/push/send}") String endpoint) {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(10));
        this.client = builder.requestFactory(requests).baseUrl(endpoint).build();
    }

    @Override
    public void send(String token, String title, String body, Map<String, Object> data) {
        Map<String, Object> message = Map.of(
                "to", token,
                "title", title,
                "body", body,
                "data", data,
                "sound", "default",
                "priority", "high",
                "channelId", "reminders");
        ExpoResponse response = client.post()
                .body(message)
                .retrieve()
                .body(ExpoResponse.class);
        if (response == null || response.data() == null || response.data().size() != 1
                || !"ok".equals(response.data().getFirst().status())) {
            throw new PushDeliveryException();
        }
    }

    private record ExpoResponse(List<ExpoTicket> data) {
    }

    private record ExpoTicket(String status) {
    }
}
