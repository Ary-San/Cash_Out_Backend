package com.checkout.backend.security;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Las sesiones cerradas cuyo token de acceso todavia no vencio.
 *
 * Cerrar una sesion revoca su refresh token, pero el token de acceso es un JWT
 * que no se consulta contra la base y sigue sirviendo hasta que vence (minutos).
 * Si alguien entro a tu cuenta y le cierras la sesion, esos minutos importan:
 * por eso el filtro JWT mira esta lista y rechaza los tokens de una sesion
 * cerrada en el acto.
 *
 * Cada sesion se recuerda solo lo que dura un token de acceso; despues ya no
 * hace falta. En memoria, como los demas conteos de seguridad: con una sola
 * tarea en ECS alcanza (con dos, cada una tendria su lista).
 */
@Component
public class RevokedSessions {

    private final Map<String, Instant> revoked = new ConcurrentHashMap<>();
    private final JwtProperties properties;
    private final Clock clock;

    public RevokedSessions(JwtProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public void add(Collection<String> sessionIds) {
        Instant now = Instant.now(clock);
        revoked.values().removeIf(until -> until.isBefore(now));
        Instant until = now.plus(properties.expirationAccess());
        sessionIds.stream().filter(id -> id != null && !id.isBlank()).forEach(id -> revoked.put(id, until));
    }

    public boolean contains(String sessionId) {
        if (sessionId == null) {
            return false;
        }
        Instant until = revoked.get(sessionId);
        return until != null && until.isAfter(Instant.now(clock));
    }

    /** Lo usan las pruebas. */
    public void clear() {
        revoked.clear();
    }

}
