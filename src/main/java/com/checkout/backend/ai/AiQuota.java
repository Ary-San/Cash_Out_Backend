package com.checkout.backend.ai;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cuantas veces al dia se puede usar a Claude: por usuario y en total.
 *
 * Cada llamada cuesta plata de verdad (los creditos de la consola de
 * Anthropic), asi que un usuario que escriba en bucle no puede vaciarlos. El
 * conteo vive en memoria: con una sola tarea en ECS alcanza, y un reinicio solo
 * lo regala de nuevo, que es un error del lado barato.
 *
 * El tope por usuario no alcanza solo, y de ahi el segundo: quien quiera gastar
 * los creditos no tiene que insistir con una cuenta, le basta crear varias, que
 * el registro es abierto. El tope total es el que pone un techo al gasto del dia
 * sin importar cuantas cuentas haya detras. Es aproximado a proposito —dos
 * peticiones a la vez pueden pasarse por una— porque es un techo de costo, no un
 * saldo: el que tiene que ser exacto es el de cada usuario, que es el que
 * decide si una persona puede seguir usando la app.
 */
@Component
public class AiQuota {

    public enum Use { PARSER, ASSISTANT }

    /** No es un id de usuario posible, asi que no choca con los suyos. */
    private static final String EVERYONE = "todos";

    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int parserPerDay;
    private final int assistantPerDay;
    private final int parserGlobalPerDay;
    private final int assistantGlobalPerDay;

    public AiQuota(Clock clock,
                   @Value("${app.ai.parser-per-day:200}") int parserPerDay,
                   @Value("${app.ai.assistant-per-day:30}") int assistantPerDay,
                   @Value("${app.ai.parser-global-per-day:3000}") int parserGlobalPerDay,
                   @Value("${app.ai.assistant-global-per-day:300}") int assistantGlobalPerDay) {
        this.clock = clock;
        this.parserPerDay = parserPerDay;
        this.assistantPerDay = assistantPerDay;
        this.parserGlobalPerDay = parserGlobalPerDay;
        this.assistantGlobalPerDay = assistantGlobalPerDay;
    }

    /** Cuenta un uso si queda cupo del usuario y del dia; false si alguno se agoto. */
    public boolean tryUse(long userId, Use use) {
        LocalDate today = LocalDate.now(clock);
        // Lo de dias anteriores ya no sirve: se descarta para que el mapa no crezca.
        counts.keySet().removeIf(key -> !key.startsWith(today + ":"));
        // Primero el del usuario: si ya no tiene cupo, insistir no puede gastar el
        // del dia. Al reves, una sola cuenta en bucle dejaba a todos sin asistente.
        String mine = key(today, use, String.valueOf(userId));
        if (!count(mine, limit(use))) {
            return false;
        }
        if (!count(key(today, use, EVERYONE), globalLimit(use))) {
            // Sin lugar en el total, nadie llamo a Claude: se le devuelve el suyo.
            counts.computeIfPresent(mine, (ignored, used) -> used > 0 ? used - 1 : 0);
            return false;
        }
        return true;
    }

    /** Borra los conteos; lo usan las pruebas, que repiten ids de usuario entre casos. */
    public void clear() {
        counts.clear();
    }

    /** Lo que le queda hoy a este usuario, sin pasarse de lo que queda para todos. */
    public int remaining(long userId, Use use) {
        LocalDate today = LocalDate.now(clock);
        int mine = limit(use) - counts.getOrDefault(key(today, use, String.valueOf(userId)), 0);
        int everyone = globalLimit(use) - counts.getOrDefault(key(today, use, EVERYONE), 0);
        return Math.max(0, Math.min(mine, everyone));
    }

    /** Suma uno si la clave esta por debajo de su tope; false si ya llego. */
    private boolean count(String key, int limit) {
        int[] used = {0};
        counts.compute(key, (ignored, current) -> {
            used[0] = current == null ? 0 : current;
            return used[0] < limit ? used[0] + 1 : used[0];
        });
        return used[0] < limit;
    }

    private static String key(LocalDate day, Use use, String who) {
        return day + ":" + use + ":" + who;
    }

    private int limit(Use use) {
        return use == Use.PARSER ? parserPerDay : assistantPerDay;
    }

    private int globalLimit(Use use) {
        return use == Use.PARSER ? parserGlobalPerDay : assistantGlobalPerDay;
    }

}
