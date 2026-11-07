package com.checkout.backend.assistant.detected.gmail;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuracion de la lectura de correos del banco.
 *
 * @param clientId     el mismo ID de cliente de Google del login (GOOGLE_CLIENT_ID)
 * @param clientSecret el secreto de ese cliente (GOOGLE_CLIENT_SECRET): sin el, conectar Gmail responde 503
 * @param redirectUri  a donde vuelve Google despues del permiso: GET /api/v1/gmail/callback de este backend
 * @param senders      los remitentes (o dominios) de los bancos: solo se leen esos correos
 */
@ConfigurationProperties(prefix = "gmail")
public record GmailProperties(String clientId, String clientSecret, String redirectUri, List<String> senders) {

    public GmailProperties {
        senders = senders == null ? List.of() : List.copyOf(senders);
    }

    public boolean configured() {
        return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank()
                && redirectUri != null && !redirectUri.isBlank();
    }
}
