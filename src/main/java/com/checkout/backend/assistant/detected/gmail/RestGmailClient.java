package com.checkout.backend.assistant.detected.gmail;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

/** GmailClient contra las APIs REST de Google, sin librerias extra. */
@Component
public class RestGmailClient implements GmailClient {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String GMAIL = "https://gmail.googleapis.com/gmail/v1/users/me";
    private static final int MAX_RESULTS = 100;
    /** Tope de paginas por busqueda: un mes de avisos de un banco cabe de sobra en 500 correos. */
    private static final int MAX_PAGES = 5;

    private final GmailProperties properties;
    private final RestClient http;

    public RestGmailClient(GmailProperties properties) {
        this.properties = properties;
        Duration timeout = Duration.ofSeconds(10);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Grant exchangeCode(String code) {
        Map<String, Object> tokens = token(form("code", code, "redirect_uri", properties.redirectUri(), "grant_type", "authorization_code"));
        Object refresh = tokens.get("refresh_token");
        if (refresh == null) {
            throw new Revoked("Google no entregó un permiso duradero; vuelve a conectar Gmail.");
        }
        Map<String, Object> profile = http.get().uri(GMAIL + "/profile")
                .header("Authorization", "Bearer " + tokens.get("access_token"))
                .retrieve().body(JSON);
        return new Grant(refresh.toString(), String.valueOf(profile == null ? "" : profile.get("emailAddress")));
    }

    @Override
    public String accessToken(String refreshToken) {
        return String.valueOf(token(form("refresh_token", refreshToken, "grant_type", "refresh_token")).get("access_token"));
    }

    @Override
    public List<String> search(String accessToken, String query) {
        try {
            return searchPages(accessToken, query);
        } catch (HttpClientErrorException e) {
            throw limitOr(e);
        }
    }

    private List<String> searchPages(String accessToken, String query) {
        List<String> ids = new ArrayList<>();
        String pageToken = "";
        for (int i = 0; i < MAX_PAGES && pageToken != null; i++) {
            Map<String, Object> page = http.get()
                    .uri(GMAIL + "/messages?maxResults={max}&q={q}&pageToken={page}", MAX_RESULTS, query, pageToken)
                    .header("Authorization", "Bearer " + accessToken)
                    .retrieve().body(JSON);
            if (page == null) break;
            if (page.get("messages") instanceof List<?> messages) {
                for (Object m : messages) {
                    if (m instanceof Map<?, ?> item) ids.add(String.valueOf(item.get("id")));
                }
            }
            pageToken = page.get("nextPageToken") instanceof String next && !next.isBlank() ? next : null;
        }
        return ids;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Message message(String accessToken, String id) {
        Map<String, Object> m;
        try {
            m = http.get().uri(GMAIL + "/messages/{id}?format=full", id)
                    .header("Authorization", "Bearer " + accessToken)
                    .retrieve().body(JSON);
        } catch (HttpClientErrorException e) {
            throw limitOr(e);
        }
        Map<String, Object> payload = m == null ? Map.of() : (Map<String, Object>) m.getOrDefault("payload", Map.of());
        String from = header(payload, "From");
        String subject = header(payload, "Subject");
        Instant received = m == null || m.get("internalDate") == null ? Instant.now()
                : Instant.ofEpochMilli(Long.parseLong(m.get("internalDate").toString()));
        String plain = part(payload, "text/plain");
        String text = plain != null ? plain : BankEmailReader.htmlToText(part(payload, "text/html"));
        return new Message(id, from, subject, received, text == null ? "" : text);
    }

    /**
     * Gmail responde 429, o 403 con "rateLimitExceeded", cuando se pasa la cuota por minuto
     * del usuario (6000 unidades; cada correo cuesta 5). Eso no es un error del servidor:
     * se avisa para esperar. Cualquier otro error sigue igual.
     */
    static RuntimeException limitOr(HttpClientErrorException e) {
        String body = e.getResponseBodyAsString();
        boolean limited = e.getStatusCode().value() == 429
                || (e.getStatusCode().value() == 403 && (body.contains("rateLimitExceeded") || body.contains("RATE_LIMIT_EXCEEDED")
                        || body.contains("userRateLimitExceeded")));
        return limited ? new RateLimited("Gmail: cuota por minuto agotada") : e;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Message metadata(String accessToken, String id) {
        Map<String, Object> m;
        try {
            m = http.get().uri(GMAIL + "/messages/{id}?format=metadata&metadataHeaders=From&metadataHeaders=Subject", id)
                    .header("Authorization", "Bearer " + accessToken)
                    .retrieve().body(JSON);
        } catch (HttpClientErrorException e) {
            throw limitOr(e);
        }
        Map<String, Object> payload = m == null ? Map.of() : (Map<String, Object>) m.getOrDefault("payload", Map.of());
        Instant received = m == null || m.get("internalDate") == null ? Instant.now()
                : Instant.ofEpochMilli(Long.parseLong(m.get("internalDate").toString()));
        String snippet = m == null || m.get("snippet") == null ? "" : String.valueOf(m.get("snippet"));
        return new Message(id, header(payload, "From"), header(payload, "Subject"), received, snippet);
    }

    @Override
    public void revoke(String refreshToken) {
        try {
            http.post().uri("https://oauth2.googleapis.com/revoke?token={t}", refreshToken).retrieve().toBodilessEntity();
        } catch (RuntimeException ignored) {
            // Si ya estaba revocado o Google no responde, igual se borra de la base.
        }
    }

    private Map<String, Object> token(MultiValueMap<String, String> form) {
        form.add("client_id", properties.clientId());
        form.add("client_secret", properties.clientSecret());
        try {
            Map<String, Object> body = http.post().uri(TOKEN_URL).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(JSON);
            return body == null ? Map.of() : body;
        } catch (HttpClientErrorException e) {
            // invalid_grant: el permiso vencio o el usuario lo quito desde su cuenta de Google.
            throw new Revoked("Google rechazó el permiso de Gmail: " + e.getStatusCode());
        }
    }

    private static MultiValueMap<String, String> form(String... pairs) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        for (int i = 0; i < pairs.length; i += 2) form.add(pairs[i], pairs[i + 1]);
        return form;
    }

    @SuppressWarnings("unchecked")
    private static String header(Map<String, Object> payload, String name) {
        if (payload.get("headers") instanceof List<?> headers) {
            for (Object h : headers) {
                Map<String, Object> item = (Map<String, Object>) h;
                if (name.equalsIgnoreCase(String.valueOf(item.get("name")))) return String.valueOf(item.get("value"));
            }
        }
        return "";
    }

    /** El primer cuerpo del tipo pedido, buscando tambien dentro de las partes anidadas. */
    @SuppressWarnings("unchecked")
    private static String part(Map<String, Object> payload, String mime) {
        if (mime.equals(payload.get("mimeType")) && payload.get("body") instanceof Map<?, ?> body && body.get("data") != null) {
            return new String(Base64.getUrlDecoder().decode(body.get("data").toString()), StandardCharsets.UTF_8);
        }
        if (payload.get("parts") instanceof List<?> parts) {
            for (Object p : parts) {
                String found = part((Map<String, Object>) p, mime);
                if (found != null) return found;
            }
        }
        return null;
    }
}
