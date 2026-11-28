package com.checkout.backend.assistant.detected.gmail;

import java.time.Instant;
import java.util.List;

/** Lo que Cash-Out le pide a Google: el permiso, la cuenta y los correos del banco. */
public interface GmailClient {

    /** Cambia el codigo que devuelve Google por el permiso duradero (refresh token) y la cuenta. */
    Grant exchangeCode(String code);

    /** Un acceso de una hora a partir del permiso. Lanza Revoked si Google ya no lo acepta. */
    String accessToken(String refreshToken);

    /** Los ids de los correos que cumplen la busqueda de Gmail (from:..., after:...). */
    List<String> search(String accessToken, String query);

    Message message(String accessToken, String id);

    /**
     * Solo remitente, asunto, fecha y el fragmento que Gmail muestra en la bandeja (en
     * text): para las suscripciones no hace falta bajar el correo entero.
     */
    default Message metadata(String accessToken, String id) {
        return message(accessToken, id);
    }

    /** Avisa a Google que Cash-Out deja de usar el permiso. Si falla, igual se borra de la base. */
    void revoke(String refreshToken);

    record Grant(String refreshToken, String email) {
    }

    /** Un correo ya bajado: remitente, asunto, cuando llego y su texto (el HTML pasado a texto). */
    record Message(String id, String from, String subject, Instant receivedAt, String text) {
    }

    /** Google limita cuanto se lee por minuto y por usuario: hay que esperar y volver a intentar. */
    class RateLimited extends RuntimeException {
        public RateLimited(String message) {
            super(message);
        }
    }

    /** Google rechazo el permiso: el usuario lo quito o vencio (en modo de prueba, a los 7 dias). */
    class Revoked extends RuntimeException {
        public Revoked(String message) {
            super(message);
        }
    }
}
