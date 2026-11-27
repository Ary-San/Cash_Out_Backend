package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.security.OpaqueTokens;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Los permisos de Gmail que Google acaba de conceder y todavia no se guardaron,
 * esperando que el dueno de la sesion los confirme.
 *
 * Existe para cerrar un agujero del flujo anterior. Google vuelve al backend sin
 * la sesion del usuario, asi que el unico dato que decia de quien era el permiso
 * era el "state" firmado, y ese viaja en una direccion que se puede compartir:
 * quien pedia conectar su propio Gmail podia mandarle esa direccion a otra
 * persona, y si ella aceptaba, su permiso quedaba guardado en la cuenta del
 * primero, que empezaba a recibir los avisos del banco de la victima.
 *
 * Ahora la vuelta de Google no guarda nada: deja aqui el codigo con un ticket de
 * un solo uso, y la conexion se completa con una peticion autenticada
 * (POST /gmail/confirm) en la que se comprueba que quien confirma es el mismo
 * usuario del "state". El ticket solo llega al navegador que hizo el recorrido,
 * y el codigo de Google caduca sin usarse si nadie lo confirma.
 *
 * En memoria a proposito: son segundos de vida, y un reinicio solo obliga a
 * volver a conectar.
 */
@Component
public class GmailPendingGrants {

    /** Lo que tarda una persona en volver del redirect y confirmar; pasado eso, se reconecta. */
    static final Duration LIFETIME = Duration.ofMinutes(10);
    private static final int TICKET_BYTES = 32;

    /**
     * @param code el codigo de autorizacion de Google, todavia sin canjear
     */
    record Pending(long userId, String code, Instant expiresAt) {
    }

    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public GmailPendingGrants(Clock clock) {
        this.clock = clock;
    }

    /** Guarda el codigo y devuelve el ticket con el que se confirma. */
    String remember(long userId, String code) {
        Instant now = Instant.now(clock);
        pending.values().removeIf(entry -> entry.expiresAt().isBefore(now));
        String ticket = OpaqueTokens.generate(random, TICKET_BYTES);
        pending.put(ticket, new Pending(userId, code, now.plus(LIFETIME)));
        return ticket;
    }

    /** Lo entrega una sola vez: un ticket usado o vencido ya no vale. */
    Optional<Pending> take(String ticket) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }
        Pending found = pending.remove(ticket);
        return found == null || found.expiresAt().isBefore(Instant.now(clock)) ? Optional.empty() : Optional.of(found);
    }

}
