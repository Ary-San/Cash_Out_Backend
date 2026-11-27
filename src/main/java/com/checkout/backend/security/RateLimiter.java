package com.checkout.backend.security;

import com.checkout.backend.exceptions.TooManyRequestsException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cuantas veces se puede repetir algo desde la misma clave en una ventana de
 * tiempo.
 *
 * Esta pensado para las puertas que se pueden forzar probando: el inicio de
 * sesion, el registro y los codigos de WhatsApp. Sin un limite, adivinar una
 * contrasena o un codigo de seis digitos no cuesta nada mas que tiempo de red,
 * y el reintento no deja rastro porque cada peticion es, una por una,
 * perfectamente legitima.
 *
 * El conteo vive en memoria y la ventana es fija: con una sola tarea en ECS
 * alcanza, y un reinicio solo regala la ventana en curso. Un contador en la
 * base seria exacto entre varias instancias, pero convertiria cada intento
 * fallido en una escritura, que es justo lo que un ataque por fuerza bruta
 * quiere provocar.
 *
 * Las claves las arma quien llama, y conviene que incluyan de que se trata
 * ("login:ana@utec.edu.pe"): asi dos limites distintos no se pisan.
 */
@Component
public class RateLimiter {

    /** Mas alla de esto se limpia lo vencido; antes no vale la pena recorrer el mapa. */
    private static final int PRUNE_OVER = 1_000;

    private record Window(long startedAt, long lengthMs, int count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final Clock clock;
    private final boolean enabled;

    /**
     * @param enabled en false no limita nada. Es lo que usan las pruebas, que
     *                registran decenas de usuarios desde la misma direccion;
     *                en cualquier otro entorno queda encendido.
     */
    public RateLimiter(Clock clock, @Value("${security.rate-limit.enabled:true}") boolean enabled) {
        this.clock = clock;
        this.enabled = enabled;
    }

    /** true si queda cupo, y entonces cuenta este intento. */
    public boolean tryAcquire(String key, int limit, Duration window) {
        if (!enabled) {
            return true;
        }
        long now = clock.millis();
        long lengthMs = window.toMillis();
        if (windows.size() > PRUNE_OVER) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().startedAt() >= entry.getValue().lengthMs());
        }
        boolean[] allowed = {false};
        windows.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt() >= current.lengthMs()) {
                allowed[0] = true;
                return new Window(now, lengthMs, 1);
            }
            if (current.count() < limit) {
                allowed[0] = true;
                return new Window(current.startedAt(), current.lengthMs(), current.count() + 1);
            }
            return current;
        });
        return allowed[0];
    }

    /** Igual que {@link #tryAcquire}, pero corta la peticion con un 429. */
    public void check(String key, int limit, Duration window, String message) {
        if (!tryAcquire(key, limit, window)) {
            throw new TooManyRequestsException(message);
        }
    }

    /**
     * La direccion del cliente. Detras del balanceador y de Vercel la peticion
     * llega con X-Forwarded-For, y gracias a server.forward-headers-strategy
     * Spring ya la resolvio: sin eso, todas las peticiones compartirian la
     * direccion del proxy y un solo usuario agotaria el limite de todos.
     */
    public static String clientIp(HttpServletRequest request) {
        String address = request.getRemoteAddr();
        return address == null || address.isBlank() ? "desconocida" : address;
    }

    /** Borra los conteos; lo usan las pruebas, que repiten claves entre casos. */
    public void clear() {
        windows.clear();
    }

}
