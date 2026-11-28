package com.checkout.backend.subscription;

import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.Subscription.Status;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Las reglas fijas de las suscripciones. Claude solo lee los correos y dice que
 * paso en cada uno (un cobro, un aviso de renovacion, un pago rechazado, una
 * cancelacion); el estado lo decide esto, con fechas.
 */
public final class SubscriptionRules {

    public enum EventType { CHARGE, RENEWAL_NOTICE, TRIAL_END, PAYMENT_FAILED, CANCELLED }

    /** Lo que se sabe de un correo o de un movimiento, ya sin el texto. */
    public record Event(String service, String domain, BigDecimal amount, String currency, Period period, EventType type, LocalDate date) {
    }

    public record Summary(String key, String service, String domain, BigDecimal amount, String currency, Period period,
                          LocalDate lastCharge, LocalDate nextExpected, Status status, int evidence, EventType lastEvent,
                          LocalDate lastEventDate) {
    }

    private SubscriptionRules() {
    }

    /** "Netflix", "NETFLIX.COM" y "Netflíx" son la misma: minusculas, sin tildes, sin simbolos ni ".com". */
    public static String key(String service) {
        String plain = Normalizer.normalize(service == null ? "" : service, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("\\.(com|pe|net|org|tv)\\b", "").replaceAll("[^a-z0-9]+", " ").strip();
        return plain.length() > 80 ? plain.substring(0, 80) : plain;
    }

    /** Junta los eventos por servicio y resume cada uno. */
    public static List<Summary> summarize(List<Event> events, LocalDate today) {
        Map<String, List<Event>> byService = new LinkedHashMap<>();
        for (Event e : events) {
            String key = key(e.service());
            if (!key.isEmpty()) byService.computeIfAbsent(key, k -> new ArrayList<>()).add(e);
        }
        return byService.entrySet().stream().map(entry -> summary(entry.getKey(), entry.getValue(), today)).toList();
    }

    static Summary summary(String key, List<Event> events, LocalDate today) {
        List<Event> sorted = events.stream().sorted(Comparator.comparing(Event::date)).toList();
        Event latest = sorted.getLast();
        Optional<LocalDate> lastCharge = last(sorted, EventType.CHARGE);
        Optional<LocalDate> lastCancel = last(sorted, EventType.CANCELLED);
        Period period = period(sorted);
        Status status;
        if (lastCancel.isPresent() && (lastCharge.isEmpty() || !lastCancel.get().isBefore(lastCharge.get()))) {
            status = Status.CANCELLED;
        } else if (latest.type() == EventType.PAYMENT_FAILED) {
            status = Status.PAYMENT_FAILED;
        } else if (lastCharge.isEmpty()) {
            // Solo avisos (renovacion, fin de prueba): activa si el aviso es reciente.
            status = ChronoUnit.DAYS.between(latest.date(), today) <= 45 ? Status.ACTIVE : Status.MAYBE_EXPIRED;
        } else {
            status = ChronoUnit.DAYS.between(lastCharge.get(), today) <= window(period) ? Status.ACTIVE : Status.MAYBE_EXPIRED;
        }
        Event priced = sorted.reversed().stream().filter(e -> e.type() == EventType.CHARGE && e.amount() != null).findFirst()
                .orElse(sorted.reversed().stream().filter(e -> e.amount() != null).findFirst().orElse(latest));
        LocalDate next = status == Status.ACTIVE && lastCharge.isPresent() ? nextAfter(lastCharge.get(), period, today) : null;
        String domain = sorted.stream().map(Event::domain).filter(d -> d != null && !d.isBlank()).reduce((a, b) -> b).orElse(null);
        // El nombre como lo escribe el servicio ("Spotify"), no la clave de un movimiento ("spotify").
        String name = sorted.reversed().stream().map(e -> e.service().strip()).filter(n -> !n.equals(key)).findFirst()
                .orElse(latest.service().strip());
        return new Summary(key, name, domain, priced.amount(), priced.currency() == null ? "PEN" : priced.currency(),
                period, lastCharge.orElse(null), next, status, events.size(), latest.type(), latest.date());
    }

    /** Hasta cuantos dias despues del ultimo cobro sigue "activa": un poco mas que el periodo. */
    static long window(Period period) {
        return switch (period) {
            case WEEKLY -> 9;
            case QUARTERLY -> 100;
            case SEMIANNUAL -> 195;
            case YEARLY -> 395;
            default -> 35;
        };
    }

    /** El proximo cobro esperado: el ultimo mas un periodo (o los que hagan falta para pasar de hoy). */
    static LocalDate nextAfter(LocalDate last, Period period, LocalDate today) {
        LocalDate next = step(last, period);
        while (next.isBefore(today)) next = step(next, period);
        return next;
    }

    static LocalDate step(LocalDate date, Period period) {
        return switch (period) {
            case WEEKLY -> date.plusWeeks(1);
            case QUARTERLY -> date.plusMonths(3);
            case SEMIANNUAL -> date.plusMonths(6);
            case YEARLY -> date.plusYears(1);
            default -> date.plusMonths(1);
        };
    }

    /** El periodo que mas dice Claude; si no dice, el que sale de la distancia entre cobros. */
    static Period period(List<Event> sorted) {
        Map<Period, Integer> votes = new EnumMap<>(Period.class);
        sorted.stream().map(Event::period).filter(p -> p != null && p != Period.UNKNOWN).forEach(p -> votes.merge(p, 1, Integer::sum));
        if (!votes.isEmpty()) {
            return votes.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        }
        List<LocalDate> charges = sorted.stream().filter(e -> e.type() == EventType.CHARGE).map(Event::date).toList();
        return fromGaps(charges);
    }

    /** 5 a 9 dias entre cobros: semanal; 25 a 35: mensual; 330 a 400: anual. */
    static Period fromGaps(List<LocalDate> dates) {
        if (dates.size() < 2) return Period.UNKNOWN;
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < dates.size(); i++) gaps.add(ChronoUnit.DAYS.between(dates.get(i - 1), dates.get(i)));
        long median = gaps.stream().sorted().toList().get(gaps.size() / 2);
        if (median >= 5 && median <= 9) return Period.WEEKLY;
        if (median >= 25 && median <= 35) return Period.MONTHLY;
        if (median >= 330 && median <= 400) return Period.YEARLY;
        return Period.UNKNOWN;
    }

    /**
     * Sin Gmail: un gasto con la misma descripcion y un monto parecido (±15 %) que se
     * repite cada ~mes (o cada ~año). Necesita al menos 2 cobros con esa distancia.
     */
    public static List<Event> fromMovements(List<Event> expenses) {
        Map<String, List<Event>> byKey = new LinkedHashMap<>();
        for (Event e : expenses) {
            String key = key(serviceName(e.service()));
            if (key.length() >= 3 && e.amount() != null) byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(e);
        }
        List<Event> found = new ArrayList<>();
        for (List<Event> group : byKey.values()) {
            if (group.size() < 2) continue;
            List<BigDecimal> amounts = group.stream().map(Event::amount).sorted().toList();
            BigDecimal median = amounts.get(amounts.size() / 2);
            // Un pago de servicio (luz, agua, telefono) cambia de monto cada mes: lo que lo hace fijo es pagarle a la misma empresa.
            boolean servicePayment = group.stream().anyMatch(e -> e.service().toLowerCase(Locale.ROOT).startsWith("pago de"));
            BigDecimal share = servicePayment ? new BigDecimal("0.6") : new BigDecimal("0.15");
            BigDecimal tolerance = median.multiply(share).setScale(2, RoundingMode.HALF_UP);
            List<Event> similar = group.stream().filter(e -> e.amount().subtract(median).abs().compareTo(tolerance) <= 0)
                    .sorted(Comparator.comparing(Event::date)).toList();
            Period period = fromGaps(similar.stream().map(Event::date).toList());
            if (similar.size() >= 2 && period != Period.UNKNOWN) {
                similar.forEach(e -> found.add(new Event(serviceName(e.service()), null, e.amount(), e.currency(), period, EventType.CHARGE, e.date())));
            }
        }
        return found;
    }

    private static final java.util.regex.Pattern MONTH_NOTE = java.util.regex.Pattern.compile(
            "\\s*\\((enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre)\\s+\\d{4}\\)",
            java.util.regex.Pattern.CASE_INSENSITIVE);

    /**
     * El nombre del servicio en un movimiento: "Pago de WIN Internet (noviembre 2026)" es
     * "WIN Internet" (sin el mes, que cambia cada vez, ni el "Pago de").
     */
    public static String serviceName(String description) {
        String name = MONTH_NOTE.matcher(description == null ? "" : description).replaceAll("").strip();
        if (name.toLowerCase(Locale.ROOT).startsWith("pago de ")) name = name.substring(8).strip();
        // "WIN Internet · recibo de luz": lo de despues del punto medio es el detalle, no el servicio.
        int dot = name.indexOf(" · ");
        if (dot > 0) name = name.substring(0, dot).strip();
        return name.isEmpty() ? description : name;
    }

    private static Optional<LocalDate> last(List<Event> sorted, EventType type) {
        return sorted.stream().filter(e -> e.type() == type).map(Event::date).max(Comparator.naturalOrder());
    }
}
