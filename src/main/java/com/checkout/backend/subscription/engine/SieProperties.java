package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Period;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Lo ajustable del motor (subscriptions.sie.* en application.properties). Todo tiene
 * un valor por defecto: sin configurar nada, el motor funciona con estos.
 *
 * @param highThreshold   desde este puntaje es una suscripcion confirmada
 * @param mediumThreshold desde este, "probable": se muestra para que la persona la confirme
 * @param contractCap     tope de lo que suma lo que dice el proveedor (renovacion, periodo, fecha, plan)
 * @param paymentsCap     tope de lo que suman los pagos repetidos
 * @param pastDueDays     dias desde un pago rechazado sin un cobro despues para pasar a PAST_DUE
 * @param weights         el peso de cada prueba; las que no se pongan usan el de {@link #DEFAULT_WEIGHTS}
 * @param bands           los dias entre cobros de cada periodicidad, como "25-35"
 */
@ConfigurationProperties(prefix = "subscriptions.sie")
public record SieProperties(Integer highThreshold, Integer mediumThreshold, Integer contractCap, Integer paymentsCap, Integer pastDueDays,
                            Map<EvidenceType, Integer> weights, Map<Period, String> bands) {

    public static final Map<EvidenceType, Integer> DEFAULT_WEIGHTS = new EnumMap<>(Map.ofEntries(
            Map.entry(EvidenceType.AUTO_RENEWAL, 35),
            Map.entry(EvidenceType.EXPLICIT_PERIOD, 30),
            Map.entry(EvidenceType.NEXT_BILLING_DATE, 25),
            Map.entry(EvidenceType.ACTIVE_PLAN, 30),
            Map.entry(EvidenceType.COMPATIBLE_PAYMENTS, 30),
            Map.entry(EvidenceType.THREE_CYCLES, 20),
            Map.entry(EvidenceType.TRIAL_CONVERSION, 25),
            // Un negocio que solo cobra por suscripcion pesa como una fecha de proximo cobro; solo cuenta si hay algo mas.
            Map.entry(EvidenceType.KNOWN_SUBSCRIPTION_SERVICE, 25),
            Map.entry(EvidenceType.ONE_TIME, -100),
            Map.entry(EvidenceType.SINGLE_RECEIPT, -70),
            Map.entry(EvidenceType.ORDER_OR_TRIP, -60),
            Map.entry(EvidenceType.NEWSLETTER, -100),
            Map.entry(EvidenceType.MARKETING, -100),
            Map.entry(EvidenceType.FREQUENT_PURCHASE_MERCHANT, -60)));

    public static final Map<Period, String> DEFAULT_BANDS = new EnumMap<>(Map.of(
            Period.WEEKLY, "6-8", Period.MONTHLY, "25-35", Period.QUARTERLY, "80-100", Period.SEMIANNUAL, "165-195", Period.YEARLY, "350-380"));

    public SieProperties {
        highThreshold = highThreshold == null ? 80 : highThreshold;
        mediumThreshold = mediumThreshold == null ? 55 : mediumThreshold;
        contractCap = contractCap == null ? 85 : contractCap;
        paymentsCap = paymentsCap == null ? 50 : paymentsCap;
        pastDueDays = pastDueDays == null ? 7 : pastDueDays;
        Map<EvidenceType, Integer> w = new EnumMap<>(DEFAULT_WEIGHTS);
        if (weights != null) w.putAll(weights);
        weights = Map.copyOf(w);
        Map<Period, String> b = new EnumMap<>(DEFAULT_BANDS);
        if (bands != null) b.putAll(bands);
        bands = Map.copyOf(b);
        if (mediumThreshold > highThreshold) throw new IllegalArgumentException("subscriptions.sie.medium-threshold no puede pasar al high-threshold");
    }

    public static SieProperties defaults() {
        return new SieProperties(null, null, null, null, null, null, null);
    }

    public int weight(EvidenceType type) {
        return weights.getOrDefault(type, 0);
    }

    /** [min, max] dias de una periodicidad. */
    public int[] band(Period period) {
        String[] parts = bands.get(period).split("-");
        return new int[] {Integer.parseInt(parts[0].strip()), Integer.parseInt(parts[1].strip())};
    }
}
