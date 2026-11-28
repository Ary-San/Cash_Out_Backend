package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.SubscriptionReader;
import com.checkout.backend.subscription.SubscriptionRules;
import com.checkout.backend.subscription.engine.RecurrenceDetector.Payment;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * La parte pura del motor: de correos clasificados y movimientos a decisiones. Sin
 * base de datos ni red, para que el servicio y la evaluacion corran exactamente lo
 * mismo.
 */
public final class SieDecider {

    /** Un gasto anotado o un aviso pendiente: descripcion, monto y fecha. */
    public record Movement(String description, BigDecimal amount, LocalDate date) {
    }

    private final DecisionEngine engine;

    public SieDecider(SieProperties properties) {
        this.engine = new DecisionEngine(properties);
    }

    /**
     * Un correo: primero el filtro sin IA; si no lo decide, la lectura de Claude
     * (que da {@code reading}) verificada contra el texto.
     *
     * @return vacio si hacia falta Claude y no hay lectura
     */
    public static Optional<ClassifiedEmail> read(MailText mail, Function<MailText, SieReading.Item> reading) {
        String domain = SubscriptionReader.domain(mail.from());
        Optional<ClassifiedEmail> byRule = EmailPreFilter.decide(mail, domain);
        if (byRule.isPresent()) return byRule;
        SieReading.Item item = reading.apply(mail);
        return item == null ? Optional.empty() : Optional.of(EvidenceVerifier.verify(item, mail, domain));
    }

    /** Los movimientos por proveedor. "Pago de WIN Internet (noviembre 2026)" es un pago de servicio de WIN Internet. */
    public static Map<EntityResolver.Key, List<Payment>> groupMovements(List<Movement> movements) {
        Map<String, List<Payment>> byKey = new LinkedHashMap<>();
        Map<String, EntityResolver.Key> keys = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Movement m : movements) {
            if (m.description() == null || m.amount() == null || m.date() == null || m.amount().signum() <= 0) continue;
            // El mismo gasto anotado y su aviso pendiente cuentan una sola vez.
            if (!seen.add(m.date() + "|" + m.amount().stripTrailingZeros().toPlainString() + "|" + SieText.norm(m.description()))) continue;
            EntityResolver.Key key = EntityResolver.keyOf(SubscriptionRules.serviceName(m.description()), null);
            if (key.merchantKey().length() < 3) continue;
            boolean service = m.description().strip().toLowerCase(Locale.ROOT).startsWith("pago de ");
            byKey.computeIfAbsent(key.value(), k -> new ArrayList<>())
                    .add(new Payment(m.date(), m.amount(), "PEN", service ? "MOVEMENT_SERVICE" : "MOVEMENT", null));
            keys.putIfAbsent(key.value(), key);
        }
        Map<EntityResolver.Key, List<Payment>> out = new LinkedHashMap<>();
        byKey.forEach((k, list) -> out.put(keys.get(k), list));
        return out;
    }

    /**
     * El aviso del banco de un cargo de Spotify o Netflix es el cobro de la suscripcion, aunque Claude lo
     * haya leido como compra suelta (paso con un aviso real del BCP). Solo si el correo no dice "pago unico".
     */
    static ClassifiedEmail bankCharge(ClassifiedEmail e) {
        if (e.classification() != EmailClass.ONE_TIME_PURCHASE || !EmailPreFilter.bank(e.senderDomain()) || e.merchant() == null
                || e.amount() == null || e.has(EvidenceType.ONE_TIME)
                || MerchantContext.kind(e.merchant()) != MerchantContext.Kind.SUBSCRIPTION_SERVICE) {
            return e;
        }
        return new ClassifiedEmail(e.messageId(), e.date(), e.senderDomain(), EmailClass.RECURRING_PAYMENT, e.merchant(), e.product(), e.processor(),
                e.amount(), e.currency(), e.frequency(), e.autoRenew(), e.nextBillingDate(), e.accessEnds(), e.trialEnds(), e.evidence(),
                e.negative(), e.review(), e.origin(), e.note());
    }

    public List<EntityDecision> decide(List<ClassifiedEmail> emails, Map<EntityResolver.Key, List<Payment>> movements, LocalDate today) {
        List<EntityResolver.Group> groups = new ArrayList<>(EntityResolver.group(emails.stream().map(SieDecider::bankCharge).toList()));
        // Los movimientos se suman a la relacion de su proveedor si hay una sola; si no, van aparte.
        Map<String, List<EntityResolver.Group>> byMerchant = groups.stream()
                .filter(g -> g.match() != EntityResolver.Match.AMBIGUOUS)
                .collect(Collectors.groupingBy(g -> g.key().merchantKey(), LinkedHashMap::new, Collectors.toList()));
        Map<EntityResolver.Group, List<Payment>> attached = new HashMap<>();
        Map<String, List<Payment>> alone = new LinkedHashMap<>();
        Map<String, EntityResolver.Key> aloneKeys = new LinkedHashMap<>();
        movements.forEach((key, payments) -> {
            List<EntityResolver.Group> candidates = byMerchant.getOrDefault(key.merchantKey(), List.of());
            if (candidates.size() == 1) {
                attached.computeIfAbsent(candidates.getFirst(), g -> new ArrayList<>()).addAll(payments);
            } else {
                alone.computeIfAbsent(key.value(), k -> new ArrayList<>()).addAll(payments);
                aloneKeys.putIfAbsent(key.value(), key);
            }
        });
        List<EntityDecision> out = new ArrayList<>();
        for (EntityResolver.Group g : groups) out.add(engine.decide(g, attached.getOrDefault(g, List.of()), today));
        alone.forEach((key, payments) -> {
            EntityDecision d = engine.decide(new EntityResolver.Group(aloneKeys.get(key), List.of(), EntityResolver.Match.MERCHANT_ONLY), payments, today);
            // Solo con movimientos, una suscripcion queda como mucho en "probable" (un pago fijo de servicio no: su ritmo es la prueba).
            if (d.level() == Confidence.HIGH && d.kind() == Subscription.Kind.SUBSCRIPTION) d = asProbable(d);
            out.add(d);
        });
        return out;
    }

    private static EntityDecision asProbable(EntityDecision d) {
        return new EntityDecision(d.key(), d.service(), d.merchant(), d.product(), d.domain(), d.kind(), d.score(), Confidence.MEDIUM, d.excluded(),
                true, d.period(), d.amount(), d.currency(), d.firstDetected(), d.lastPayment(), d.nextBilling(), d.accessUntil(), d.trialEnds(),
                d.lifecycle(), d.billing(), d.lastEvent(), d.lastEventDate(), d.evidence(), d.negative(), d.messageIds(),
                d.reasoning().replaceFirst("^Suscripción:", "Suscripción probable (solo movimientos):"));
    }
}
