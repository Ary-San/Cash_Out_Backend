package com.checkout.backend.ai;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Cuantas veces al dia puede cada usuario usar a Claude, por funcion.
 *
 * Cada llamada cuesta plata de verdad (los creditos de la consola de
 * Anthropic), asi que un usuario que escriba en bucle no puede vaciarlos. El
 * conteo vive en memoria: con una sola tarea en ECS alcanza, y un reinicio solo
 * lo regala de nuevo, que es un error del lado barato.
 */
@Component
public class AiQuota {

    public enum Use { PARSER, ASSISTANT }

    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int parserPerDay;
    private final int assistantPerDay;

    public AiQuota(Clock clock,
                   @Value("${app.ai.parser-per-day:200}") int parserPerDay,
                   @Value("${app.ai.assistant-per-day:30}") int assistantPerDay) {
        this.clock = clock;
        this.parserPerDay = parserPerDay;
        this.assistantPerDay = assistantPerDay;
    }

    /** Cuenta un uso si queda cupo; false si ya llego al tope de hoy. */
    public boolean tryUse(long userId, Use use) {
        LocalDate today = LocalDate.now(clock);
        // Lo de dias anteriores ya no sirve: se descarta para que el mapa no crezca.
        counts.keySet().removeIf(key -> !key.startsWith(today + ":"));
        int limit = use == Use.PARSER ? parserPerDay : assistantPerDay;
        int[] used = {0};
        counts.compute(today + ":" + use + ":" + userId, (key, current) -> {
            used[0] = current == null ? 0 : current;
            return used[0] < limit ? used[0] + 1 : used[0];
        });
        return used[0] < limit;
    }

    /** Borra los conteos; lo usan las pruebas, que repiten ids de usuario entre casos. */
    public void clear() {
        counts.clear();
    }

    public int remaining(long userId, Use use) {
        int limit = use == Use.PARSER ? parserPerDay : assistantPerDay;
        return Math.max(0, limit - counts.getOrDefault(LocalDate.now(clock) + ":" + use + ":" + userId, 0));
    }

}
