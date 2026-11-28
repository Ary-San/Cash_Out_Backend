package com.checkout.backend.notification.push;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * El servicio de push de Expo: entrega a Android (FCM) y a iOS (APNs) con el token
 * de Expo de cada celular. No pide clave; el envio va desde el backend.
 */
@Component
public class ExpoPushClient {

    private static final String URL = "https://exp.host/--/api/v2/push/send";
    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    private final RestClient http;

    public ExpoPushClient() {
        Duration timeout = Duration.ofSeconds(10);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    public record Message(String to, String title, String body, Map<String, Object> data) {
    }

    /**
     * Manda los mensajes (hasta 100 por llamada) y devuelve los tokens que Expo dice
     * que ya no existen (la app se desinstalo): hay que borrarlos.
     */
    @SuppressWarnings("unchecked")
    public List<String> send(List<Message> messages) {
        List<Map<String, Object>> payload = messages.stream().map(m -> Map.<String, Object>of(
                "to", m.to(), "title", m.title(), "body", m.body(), "data", m.data(), "sound", "default", "channelId", "default")).toList();
        Map<String, Object> response = http.post().uri(URL).contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .body(payload).retrieve().body(JSON);
        List<String> gone = new ArrayList<>();
        if (response != null && response.get("data") instanceof List<?> tickets) {
            for (int i = 0; i < tickets.size() && i < messages.size(); i++) {
                if (tickets.get(i) instanceof Map<?, ?> ticket && "error".equals(ticket.get("status"))
                        && ticket.get("details") instanceof Map<?, ?> details && "DeviceNotRegistered".equals(details.get("error"))) {
                    gone.add(messages.get(i).to());
                }
            }
        }
        return gone;
    }
}
