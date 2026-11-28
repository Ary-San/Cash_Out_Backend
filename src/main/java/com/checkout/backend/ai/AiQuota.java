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

    /** PHOTO: leer la foto de una boleta. MONTHLY: escribir "Tu mes". SUBSCRIPTIONS: buscar suscripciones en Gmail. */
    public enum Use { PARSER, ASSISTANT, PHOTO, MONTHLY, SUBSCRIPTIONS }

    /** No es un id de usuario posible, asi que no choca con los suyos. */
    private static final String EVERYONE = "todos";

    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Clock clock;
    private final int parserPerDay;
    private final int assistantPerDay;
    private final int parserGlobalPerDay;
    private final int assistantGlobalPerDay;
    private final Map<Use, int[]> others;

    /** Para las pruebas: los usos nuevos con sus topes por defecto. */
    public AiQuota(Clock clock, int parserPerDay, int assistantPerDay, int parserGlobalPerDay, int assistantGlobalPerDay) {
        this(clock, parserPerDay, assistantPerDay, parserGlobalPerDay, assistantGlobalPerDay, 10, 500, 3, 300, 2, 100);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public AiQuota(Clock clock,
                   @Value("${app.ai.parser-per-day:200}") int parserPerDay,
                   @Value("${app.ai.assistant-per-day:30}") int assistantPerDay,
                   @Value("${app.ai.parser-global-per-day:3000}") int parserGlobalPerDay,
                   @Value("${app.ai.assistant-global-per-day:300}") int assistantGlobalPerDay,
                   @Value("${app.ai.photo-per-day:10}") int photoPerDay,
                   @Value("${app.ai.photo-global-per-day:500}") int photoGlobalPerDay,
                   @Value("${app.ai.monthly-per-day:3}") int monthlyPerDay,
                   @Value("${app.ai.monthly-global-per-day:300}") int monthlyGlobalPerDay,
                   @Value("${app.ai.subscriptions-per-day:2}") int subscriptionsPerDay,
                   @Value("${app.ai.subscriptions-global-per-day:100}") int subscriptionsGlobalPerDay) {
        this.clock = clock;
        this.parserPerDay = parserPerDay;
        this.assistantPerDay = assistantPerDay;
        this.parserGlobalPerDay = parserGlobalPerDay;
        this.assistantGlobalPerDay = assistantGlobalPerDay;
        this.others = Map.of(Use.PHOTO, new int[] {photoPerDay, photoGlobalPerDay},
                Use.MONTHLY, new int[] {monthlyPerDay, monthlyGlobalPerDay},
                Use.SUBSCRIPTIONS, new int[] {subscriptionsPerDay, subscriptionsGlobalPerDay});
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

    /** Devuelve un uso que no llego a gastar API (por ejemplo, Gmail corto antes de llamar a Claude). */
    public void refund(long userId, Use use) {
        LocalDate today = LocalDate.now(clock);
        counts.computeIfPresent(key(today, use, String.valueOf(userId)), (ignored, used) -> used > 0 ? used - 1 : 0);
        counts.computeIfPresent(key(today, use, EVERYONE), (ignored, used) -> used > 0 ? used - 1 : 0);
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
        return switch (use) {
            case PARSER -> parserPerDay;
            case ASSISTANT -> assistantPerDay;
            default -> others.get(use)[0];
        };
    }

    private int globalLimit(Use use) {
        return switch (use) {
            case PARSER -> parserGlobalPerDay;
            case ASSISTANT -> assistantGlobalPerDay;
            default -> others.get(use)[1];
        };
    }

}
