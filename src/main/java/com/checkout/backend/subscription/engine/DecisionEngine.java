package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Billing;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.Subscription.Kind;
import com.checkout.backend.subscription.Subscription.Lifecycle;
import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.engine.RecurrenceDetector.Payment;
import com.checkout.backend.subscription.engine.RecurrenceDetector.Recurrence;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Junta las pruebas de una relacion y decide: si es una suscripcion (o un pago fijo
 * de un servicio), con que confianza, y en que estado esta. Todo con reglas fijas:
 * Claude no decide nada aqui.
 *
 * <p>El puntaje (0 a 100) suma cada tipo de prueba una sola vez; lo que dice el
 * proveedor y los pagos repetidos tienen cada uno su tope, porque dentro de cada
 * grupo las pruebas no son independientes. Una prueba de compra unica excluye, con
 * cualquier puntaje.
 */
public final class DecisionEngine {

    private static final BigDecimal SUBSCRIPTION_TOLERANCE = new BigDecimal("0.25");
    private static final BigDecimal BILL_TOLERANCE = new BigDecimal("0.6");

    private final SieProperties properties;

    public DecisionEngine(SieProperties properties) {
        this.properties = properties;
    }

    public EntityDecision decide(EntityResolver.Group group, List<Payment> movements, LocalDate today) {
        EntityResolver.Key key = group.key();
        List<ClassifiedEmail> emails = group.emails().stream().sorted(Comparator.comparing(ClassifiedEmail::date)).toList();
        MerchantContext.Kind merchantKind = MerchantContext.kind(key.merchant());
        boolean plan = SieText.planWords(SieText.norm(key.merchant() + " " + (key.product() == null ? "" : key.product())));
        boolean frequentPurchase = merchantKind == MerchantContext.Kind.FREQUENT_PURCHASE && !plan;
        boolean servicePayment = movements.stream().anyMatch(p -> "MOVEMENT_SERVICE".equals(p.source()));
        Kind kind = merchantKind == MerchantContext.Kind.BILL || servicePayment ? Kind.RECURRING_BILL : Kind.SUBSCRIPTION;

        // Las pruebas, cada tipo una vez (la primera que aparece, con su correo).
        Map<EvidenceType, Evidence> positive = new EnumMap<>(EvidenceType.class);
        Map<EvidenceType, Evidence> negative = new EnumMap<>(EvidenceType.class);
        for (ClassifiedEmail e : emails) {
            e.evidence().forEach(ev -> positive.putIfAbsent(ev.type(), ev));
            e.negative().forEach(ev -> negative.putIfAbsent(ev.type(), ev));
        }
        if (frequentPurchase) {
            negative.putIfAbsent(EvidenceType.FREQUENT_PURCHASE_MERCHANT,
                    Evidence.rule(EvidenceType.FREQUENT_PURCHASE_MERCHANT, key.merchant() + " es de compra suelta", today));
        }

        // Lo que dice el proveedor. Una cancelacion tambien prueba que habia un plan (no suma dos veces con el plan).
        int contract = 0;
        for (EvidenceType type : List.of(EvidenceType.AUTO_RENEWAL, EvidenceType.EXPLICIT_PERIOD, EvidenceType.NEXT_BILLING_DATE,
                EvidenceType.ACTIVE_PLAN, EvidenceType.TRIAL_CONVERSION)) {
            if (positive.containsKey(type)) contract += properties.weight(type);
        }
        if (!positive.containsKey(EvidenceType.ACTIVE_PLAN) && positive.containsKey(EvidenceType.CANCELLATION)) {
            contract += properties.weight(EvidenceType.ACTIVE_PLAN);
        }
        contract = Math.min(contract, properties.contractCap());

        // Los pagos: de los correos de cobro y de los movimientos anotados.
        List<Payment> payments = new ArrayList<>(movements);
        for (ClassifiedEmail e : emails) {
            if (e.classification().paid() && e.amount() != null) {
                payments.add(new Payment(e.date(), e.amount(), e.currency(), "EMAIL", e.messageId()));
            }
        }
        Optional<Recurrence> recurrence = RecurrenceDetector.detect(payments, properties,
                kind == Kind.RECURRING_BILL ? BILL_TOLERANCE : SUBSCRIPTION_TOLERANCE);
        int paymentPoints = 0;
        List<Evidence> calculated = new ArrayList<>();
        if (recurrence.isPresent() && !frequentPurchase) {
            Recurrence r = recurrence.get();
            String rhythm = r.cycles() + " cobros " + periodWord(r.period()) + (r.priceChanged() ? " (con un cambio de precio)" : "");
            if (r.cycles() >= 2) {
                paymentPoints += properties.weight(EvidenceType.COMPATIBLE_PAYMENTS);
                calculated.add(Evidence.rule(EvidenceType.COMPATIBLE_PAYMENTS, rhythm, r.payments().getLast().date()));
            }
            if (r.cycles() >= 3) {
                paymentPoints += properties.weight(EvidenceType.THREE_CYCLES);
                calculated.add(Evidence.rule(EvidenceType.THREE_CYCLES, rhythm, r.payments().getLast().date()));
            }
            paymentPoints = Math.min(paymentPoints, properties.paymentsCap());
        }

        // Contexto: un negocio que solo cobra por suscripcion, si hay algo mas que lo respalde.
        boolean backed = contract > 0 || paymentPoints > 0 || emails.stream().anyMatch(e -> e.classification().paid());
        int context = 0;
        if (merchantKind == MerchantContext.Kind.SUBSCRIPTION_SERVICE && backed) {
            context = properties.weight(EvidenceType.KNOWN_SUBSCRIPTION_SERVICE);
            calculated.add(Evidence.rule(EvidenceType.KNOWN_SUBSCRIPTION_SERVICE, key.merchant() + " solo cobra por suscripción", today));
        }

        int penalty = negative.keySet().stream().mapToInt(properties::weight).sum();
        int score = Math.max(0, Math.min(100, contract + paymentPoints + context + penalty));

        // Reglas que ningun puntaje anula.
        boolean explicitNegative = negative.containsKey(EvidenceType.ONE_TIME) || negative.containsKey(EvidenceType.NEWSLETTER)
                || negative.containsKey(EvidenceType.MARKETING);
        boolean injected = negative.containsKey(EvidenceType.INJECTION_ATTEMPT);
        boolean excluded = explicitNegative || frequentPurchase || group.match() == EntityResolver.Match.AMBIGUOUS;
        boolean review = group.match() == EntityResolver.Match.AMBIGUOUS || injected || emails.stream().anyMatch(ClassifiedEmail::review)
                || (explicitNegative && contract > 0);

        Confidence level;
        if (kind == Kind.RECURRING_BILL) {
            // Un pago fijo se confirma por su ritmo, no por un contrato: tres meses seguidos, o dos para "probable".
            int cycles = recurrence.map(Recurrence::cycles).orElse(0);
            level = cycles >= 3 ? Confidence.HIGH : cycles == 2 ? Confidence.MEDIUM : Confidence.LOW;
        } else {
            level = score >= properties.highThreshold() ? Confidence.HIGH : score >= properties.mediumThreshold() ? Confidence.MEDIUM : Confidence.LOW;
        }
        // Un cobro verificado de un negocio que solo cobra por suscripcion (Spotify, un gimnasio), o un pago de luz o
        // internet: aunque sea uno solo, se muestra para confirmar. No se da por seguro ni suma al total.
        boolean paidOnce = !payments.isEmpty();
        if (level == Confidence.LOW && paidOnce && negative.isEmpty()
                && (kind == Kind.RECURRING_BILL || merchantKind == MerchantContext.Kind.SUBSCRIPTION_SERVICE)) {
            level = Confidence.MEDIUM;
        }
        if (excluded) level = Confidence.LOW;
        if (review && level == Confidence.HIGH) level = Confidence.MEDIUM;

        State state = state(emails, payments, recurrence, today);
        List<Evidence> evidence = new ArrayList<>(positive.values());
        evidence.addAll(calculated);
        List<Evidence> negatives = new ArrayList<>(negative.values());
        Last last = last(emails, payments);
        return new EntityDecision(key.value(), key.display(), key.merchant(), key.product(), lastDomain(emails), kind, score, level, excluded, review,
                state.period(), state.amount(), state.currency(), state.firstDetected(), state.lastPayment(), state.nextBilling(), state.accessUntil(),
                state.trialEnds(), state.lifecycle(), state.billing(), last.event(), last.date(), evidence, negatives,
                emails.stream().map(ClassifiedEmail::messageId).filter(Objects::nonNull).distinct().toList(),
                reasoning(kind, level, excluded, frequentPurchase, explicitNegative, group.match(), positive, calculated));
    }

    record State(Period period, BigDecimal amount, String currency, LocalDate firstDetected, LocalDate lastPayment, LocalDate nextBilling,
                 LocalDate accessUntil, LocalDate trialEnds, Lifecycle lifecycle, Billing billing) {
    }

    /** Los dos estados, con las fechas del proveedor cuando las hay. */
    State state(List<ClassifiedEmail> emails, List<Payment> payments, Optional<Recurrence> recurrence, LocalDate today) {
        // La periodicidad que dice el proveedor; si no, la del ritmo de los pagos.
        Map<Period, Integer> votes = new LinkedHashMap<>();
        emails.stream().map(ClassifiedEmail::frequency).filter(p -> p != null && p != Period.UNKNOWN).forEach(p -> votes.merge(p, 1, Integer::sum));
        Period period = votes.isEmpty() ? recurrence.map(Recurrence::period).orElse(Period.UNKNOWN)
                : votes.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();

        LocalDate lastPaid = payments.stream().map(Payment::date).max(Comparator.naturalOrder()).orElse(null);
        LocalDate lastFailure = latest(emails, EmailClass.PAYMENT_FAILED);
        ClassifiedEmail lastCancel = emails.stream().filter(e -> e.classification() == EmailClass.SUBSCRIPTION_CANCELLED)
                .max(Comparator.comparing(ClassifiedEmail::date)).orElse(null);
        ClassifiedEmail lastTrial = emails.stream().filter(e -> e.classification() == EmailClass.SUBSCRIPTION_TRIAL || e.trialEnds() != null)
                .max(Comparator.comparing(ClassifiedEmail::date)).orElse(null);
        LocalDate trialEnds = lastTrial == null ? null : lastTrial.trialEnds();
        LocalDate explicitNext = emails.stream().map(ClassifiedEmail::nextBillingDate).filter(Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        LocalDate first = emails.stream().map(ClassifiedEmail::date).min(Comparator.naturalOrder()).orElse(null);
        LocalDate firstPayment = payments.stream().map(Payment::date).min(Comparator.naturalOrder()).orElse(null);
        if (first == null || (firstPayment != null && firstPayment.isBefore(first))) first = firstPayment;

        // El monto: el ultimo cobrado; si no hubo cobro, el ultimo que el proveedor menciona.
        Payment lastPayment = payments.stream().max(Comparator.comparing(Payment::date)).orElse(null);
        BigDecimal amount = lastPayment != null ? lastPayment.amount() : null;
        String currency = lastPayment != null ? lastPayment.currency() : null;
        if (amount == null) {
            ClassifiedEmail priced = emails.stream().filter(e -> e.amount() != null).max(Comparator.comparing(ClassifiedEmail::date)).orElse(null);
            if (priced != null) {
                amount = priced.amount();
                currency = priced.currency();
            }
        }

        Lifecycle lifecycle;
        LocalDate accessUntil = null;
        LocalDate lastActivity = max(lastPaid, latest(emails, EmailClass.SUBSCRIPTION_RENEWAL), latest(emails, EmailClass.SUBSCRIPTION_CREATED),
                latest(emails, EmailClass.SUBSCRIPTION_TRIAL));
        if (lastCancel != null && (lastActivity == null || !lastCancel.date().isBefore(lastActivity))) {
            accessUntil = lastCancel.accessEnds();
            // Vencida solo si el proveedor dio la fecha de fin y ya paso; si no, cancelada.
            lifecycle = accessUntil != null && accessUntil.isBefore(today) ? Lifecycle.EXPIRED : Lifecycle.CANCELLED;
        } else if (trialEnds != null && !trialEnds.isBefore(today)) {
            lifecycle = Lifecycle.ACTIVE;
        } else if (explicitNext != null && !explicitNext.isBefore(today)) {
            lifecycle = Lifecycle.ACTIVE;
        } else if (lastActivity != null && period != Period.UNKNOWN) {
            LocalDate expected = explicitNext != null && explicitNext.isAfter(lastActivity) ? explicitNext : step(lastActivity, period);
            // Un margen para correos que llegan tarde; pasado ese margen sin pruebas, "posiblemente vencida", nunca "vencida".
            lifecycle = ChronoUnit.DAYS.between(expected, today) <= grace(period) ? Lifecycle.ACTIVE : Lifecycle.POSSIBLY_EXPIRED;
        } else if (lastActivity != null) {
            lifecycle = ChronoUnit.DAYS.between(lastActivity, today) <= 35 ? Lifecycle.ACTIVE : Lifecycle.UNKNOWN;
        } else {
            lifecycle = Lifecycle.UNKNOWN;
        }

        Billing billing;
        if (lastFailure != null && (lastPaid == null || lastFailure.isAfter(lastPaid))) {
            billing = ChronoUnit.DAYS.between(lastFailure, today) > properties.pastDueDays() ? Billing.PAST_DUE : Billing.PAYMENT_FAILED;
        } else if (trialEnds != null && !trialEnds.isBefore(today) && (lastPaid == null || lastPaid.isBefore(lastTrial.date()))) {
            billing = Billing.TRIAL;
        } else if (lastPaid != null) {
            billing = Billing.PAID;
        } else {
            billing = Billing.UNKNOWN;
        }

        LocalDate next = null;
        if (lifecycle == Lifecycle.ACTIVE) {
            if (explicitNext != null && !explicitNext.isBefore(today)) next = explicitNext;
            else if (trialEnds != null && !trialEnds.isBefore(today)) next = trialEnds;
            else if (lastActivity != null && period != Period.UNKNOWN) {
                next = step(lastActivity, period);
                while (next.isBefore(today)) next = step(next, period);
            }
        }
        return new State(period, amount, currency, first, lastPaid, next, accessUntil, trialEnds, lifecycle, billing);
    }

    private static LocalDate step(LocalDate date, Period period) {
        return switch (period) {
            case WEEKLY -> date.plusWeeks(1);
            case QUARTERLY -> date.plusMonths(3);
            case SEMIANNUAL -> date.plusMonths(6);
            case YEARLY -> date.plusYears(1);
            default -> date.plusMonths(1);
        };
    }

    /** Dias despues del cobro esperado antes de dudar. */
    private static long grace(Period period) {
        return switch (period) {
            case WEEKLY -> 3;
            case YEARLY -> 30;
            case QUARTERLY, SEMIANNUAL -> 15;
            default -> 10;
        };
    }

    private record Last(String event, LocalDate date) {
    }

    private static Last last(List<ClassifiedEmail> emails, List<Payment> payments) {
        ClassifiedEmail latest = emails.stream().max(Comparator.comparing(ClassifiedEmail::date)).orElse(null);
        LocalDate lastMovement = payments.stream().filter(p -> !"EMAIL".equals(p.source())).map(Payment::date).max(Comparator.naturalOrder()).orElse(null);
        if (latest == null || (lastMovement != null && lastMovement.isAfter(latest.date()))) {
            return lastMovement == null ? new Last(null, null) : new Last("CHARGE", lastMovement);
        }
        String event = switch (latest.classification()) {
            case SUBSCRIPTION_CANCELLED -> "CANCELLED";
            case PAYMENT_FAILED -> "PAYMENT_FAILED";
            case SUBSCRIPTION_TRIAL -> "TRIAL_END";
            case RECURRING_PAYMENT, SUBSCRIPTION_RENEWAL, SUBSCRIPTION_CREATED -> latest.amount() != null ? "CHARGE" : "RENEWAL_NOTICE";
            default -> null;
        };
        return new Last(event, latest.date());
    }

    private static LocalDate latest(List<ClassifiedEmail> emails, EmailClass type) {
        return emails.stream().filter(e -> e.classification() == type).map(ClassifiedEmail::date).max(Comparator.naturalOrder()).orElse(null);
    }

    private static LocalDate max(LocalDate... dates) {
        LocalDate best = null;
        for (LocalDate d : dates) if (d != null && (best == null || d.isAfter(best))) best = d;
        return best;
    }

    private static String lastDomain(List<ClassifiedEmail> emails) {
        return emails.stream().map(ClassifiedEmail::senderDomain).filter(d -> d != null && !d.isBlank()).reduce((a, b) -> b).orElse(null);
    }

    static String periodWord(Period period) {
        return switch (period) {
            case WEEKLY -> "semanales";
            case MONTHLY -> "mensuales";
            case QUARTERLY -> "trimestrales";
            case SEMIANNUAL -> "semestrales";
            case YEARLY -> "anuales";
            default -> "";
        };
    }

    private static final Map<EvidenceType, String> LABEL = new EnumMap<>(Map.of(
            EvidenceType.AUTO_RENEWAL, "renovación automática", EvidenceType.EXPLICIT_PERIOD, "periodo explícito",
            EvidenceType.NEXT_BILLING_DATE, "fecha del próximo cobro", EvidenceType.ACTIVE_PLAN, "plan confirmado",
            EvidenceType.TRIAL_CONVERSION, "prueba que pasa a pago", EvidenceType.CANCELLATION, "cancelación"));

    /** Una frase con el porque, en palabras de la persona. */
    private static String reasoning(Kind kind, Confidence level, boolean excluded, boolean frequentPurchase, boolean explicitNegative,
                                    EntityResolver.Match match, Map<EvidenceType, Evidence> positive, List<Evidence> calculated) {
        if (match == EntityResolver.Match.AMBIGUOUS) return "No se pudo saber a cuál de sus servicios corresponde.";
        if (frequentPurchase) return "Es un comercio de compras sueltas: comprar seguido ahí no es una suscripción.";
        if (explicitNegative) return "El correo dice que es una compra única o una promoción.";
        List<String> parts = new ArrayList<>();
        positive.keySet().stream().filter(LABEL::containsKey).forEach(t -> parts.add(LABEL.get(t)));
        calculated.stream().filter(e -> e.type() == EvidenceType.COMPATIBLE_PAYMENTS || e.type() == EvidenceType.THREE_CYCLES)
                .map(Evidence::quote).distinct().forEach(parts::add);
        String because = parts.isEmpty() ? "sin pruebas de un cobro recurrente" : String.join(", ", parts);
        String what = kind == Kind.RECURRING_BILL ? "Pago fijo de un servicio" : "Suscripción";
        return switch (level) {
            case HIGH -> what + ": " + because + ".";
            case MEDIUM -> what + " probable: " + because + ".";
            case LOW -> (excluded ? "Descartada" : "Pruebas insuficientes") + ": " + because + ".";
        };
    }
}
