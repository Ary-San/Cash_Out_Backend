package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Period;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Busca un ritmo en los pagos de una misma relacion: los ordena, mide los dias entre
 * cada uno y ve si caen en una banda (semanal, mensual, trimestral, semestral, anual).
 * Los montos tienen que ser compatibles: parecidos, o con un solo cambio de precio que
 * se mantiene. Las monedas no se mezclan.
 *
 * <p>Esto solo mide el ritmo. Que un ritmo sea una suscripcion lo decide
 * {@link DecisionEngine} con el resto de las pruebas: tres compras seguidas en Amazon
 * tienen ritmo y no son una suscripcion.
 */
public final class RecurrenceDetector {

    private RecurrenceDetector() {
    }

    /** @param source EMAIL o MOVEMENT */
    public record Payment(LocalDate date, BigDecimal amount, String currency, String source, String messageId) {
    }

    /**
     * @param cycles       cuantos pagos forman el ritmo (2 = dos pagos a la distancia justa)
     * @param priceChanged hubo un cambio de precio que se mantuvo
     */
    public record Recurrence(Period period, int cycles, List<Payment> payments, BigDecimal lastAmount, String currency, boolean priceChanged) {
    }

    private static final List<Period> ORDER = List.of(Period.WEEKLY, Period.MONTHLY, Period.QUARTERLY, Period.SEMIANNUAL, Period.YEARLY);

    /**
     * @param tolerance cuanto puede variar el monto del medio (0.25 = 25 %); un pago de
     *                  servicio (luz, agua) varia mas que una suscripcion
     */
    public static Optional<Recurrence> detect(List<Payment> payments, SieProperties properties, BigDecimal tolerance) {
        Map<String, List<Payment>> byCurrency = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Payment p : payments) {
            if (p.date() == null || p.amount() == null || p.amount().signum() <= 0) continue;
            // El mismo cobro visto dos veces (el correo del servicio y el aviso del banco) cuenta una sola.
            if (!seen.add(p.date() + "|" + p.amount().stripTrailingZeros().toPlainString())) continue;
            byCurrency.computeIfAbsent(p.currency() == null ? "?" : p.currency(), c -> new ArrayList<>()).add(p);
        }
        Recurrence best = null;
        for (Map.Entry<String, List<Payment>> entry : byCurrency.entrySet()) {
            List<Payment> sorted = entry.getValue().stream().sorted(Comparator.comparing(Payment::date)).toList();
            Optional<Recurrence> found = inCurrency(sorted, entry.getKey(), properties, tolerance);
            if (found.isPresent() && (best == null || found.get().cycles() > best.cycles())) best = found.get();
        }
        return Optional.ofNullable(best);
    }

    private static Optional<Recurrence> inCurrency(List<Payment> sorted, String currency, SieProperties properties, BigDecimal tolerance) {
        if (sorted.size() < 2) return Optional.empty();
        Recurrence best = null;
        for (Period period : ORDER) {
            int[] band = properties.band(period);
            // La racha mas larga de pagos seguidos a la distancia de esta periodicidad.
            List<Payment> run = new ArrayList<>(List.of(sorted.getFirst()));
            List<Payment> longest = List.of();
            for (int i = 1; i < sorted.size(); i++) {
                long gap = ChronoUnit.DAYS.between(run.getLast().date(), sorted.get(i).date());
                if (gap >= band[0] && gap <= band[1]) {
                    run.add(sorted.get(i));
                } else if (gap > band[1]) {
                    if (run.size() > longest.size()) longest = List.copyOf(run);
                    run = new ArrayList<>(List.of(sorted.get(i)));
                }
                // Un pago antes de tiempo (otra compra en medio) se salta sin cortar la racha.
            }
            if (run.size() > longest.size()) longest = List.copyOf(run);
            if (longest.size() < 2) continue;
            Optional<Boolean> priceChange = compatibleAmounts(longest, tolerance);
            if (priceChange.isEmpty()) continue;
            Recurrence candidate = new Recurrence(period, longest.size(), longest, longest.getLast().amount(), "?".equals(currency) ? null : currency,
                    priceChange.get());
            if (best == null || candidate.cycles() > best.cycles()) best = candidate;
        }
        return Optional.ofNullable(best);
    }

    /**
     * Montos parecidos al del medio (dentro de la tolerancia), o un solo cambio de
     * precio: antes y despues, cada tramo parejo.
     *
     * @return vacio si no son compatibles; true si hubo cambio de precio
     */
    static Optional<Boolean> compatibleAmounts(List<Payment> payments, BigDecimal tolerance) {
        if (within(payments, tolerance)) return Optional.of(false);
        BigDecimal tight = new BigDecimal("0.05");
        for (int cut = 1; cut < payments.size(); cut++) {
            List<Payment> before = payments.subList(0, cut);
            List<Payment> after = payments.subList(cut, payments.size());
            if (within(before, tight) && within(after, tight)) return Optional.of(true);
        }
        return Optional.empty();
    }

    private static boolean within(List<Payment> payments, BigDecimal tolerance) {
        List<BigDecimal> amounts = payments.stream().map(Payment::amount).sorted().toList();
        BigDecimal median = amounts.get(amounts.size() / 2);
        BigDecimal allowed = median.multiply(tolerance).setScale(2, RoundingMode.HALF_UP);
        return amounts.stream().allMatch(a -> a.subtract(median).abs().compareTo(allowed) <= 0);
    }
}
