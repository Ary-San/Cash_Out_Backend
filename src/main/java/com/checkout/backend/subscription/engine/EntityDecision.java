package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Billing;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.Subscription.Kind;
import com.checkout.backend.subscription.Subscription.Lifecycle;
import com.checkout.backend.subscription.Subscription.Period;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * La decision sobre una relacion de facturacion, con sus pruebas. Es lo que el motor
 * guarda en el registro y, si alcanza, en la suscripcion.
 *
 * @param excluded no es una suscripcion (compra unica, comercio de compra suelta, no se pudo relacionar)
 * @param review   no se da por segura: se muestra para que la persona decida
 */
public record EntityDecision(
        String key,
        String service,
        String merchant,
        String product,
        String domain,
        Kind kind,
        int score,
        Confidence level,
        boolean excluded,
        boolean review,
        Period period,
        BigDecimal amount,
        String currency,
        LocalDate firstDetected,
        LocalDate lastPayment,
        LocalDate nextBilling,
        LocalDate accessUntil,
        LocalDate trialEnds,
        Lifecycle lifecycle,
        Billing billing,
        String lastEvent,
        LocalDate lastEventDate,
        List<Evidence> evidence,
        List<Evidence> negative,
        List<String> messageIds,
        String reasoning) {

    /** Se muestra a la persona: confirmada (HIGH) o para confirmar (MEDIUM). */
    public boolean shown() {
        return !excluded && level != Confidence.LOW;
    }
}
