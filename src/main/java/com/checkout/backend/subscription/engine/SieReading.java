package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Period;
import com.fasterxml.jackson.annotation.JsonClassDescription;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import java.util.List;

/**
 * Lo que Claude devuelve de una tanda de correos (salida estructurada). Es una
 * lectura, no una decision: todo pasa despues por {@link EvidenceVerifier}.
 */
@JsonClassDescription("La lectura de cada correo de la tanda")
public record SieReading(@JsonPropertyDescription("Un elemento por correo, con su numero n") List<Item> items) {

    public enum AutoRenew { YES, NO, UNKNOWN }

    /** Lo que se puede citar de un correo. Las pruebas calculadas (pagos repetidos, etc.) no van aqui. */
    public enum QuoteType {
        AUTO_RENEWAL, EXPLICIT_PERIOD, NEXT_BILLING_DATE, ACTIVE_PLAN, TRIAL_CONVERSION, CANCELLATION, PAYMENT_FAILURE,
        ONE_TIME, SINGLE_RECEIPT, ORDER_OR_TRIP, NEWSLETTER, MARKETING
    }

    public record Quote(QuoteType type,
                        @JsonPropertyDescription("Copiado tal cual del correo, de 3 a 20 palabras") String text) {
    }

    public record Item(
            int n,
            EmailClass classification,
            @JsonPropertyDescription("El comercio que presta el servicio (no el banco ni el procesador de pagos); vacio si no se sabe") String merchant,
            @JsonPropertyDescription("El producto o plan (\"Premium\", \"Google One 100 GB\"); vacio si no se sabe") String product,
            @JsonPropertyDescription("El procesador de pagos si lo hay (dLocal, PayPal, Stripe, Mercado Pago); vacio si no") String processor,
            @JsonPropertyDescription("El monto cobrado o por cobrar; 0 si el correo no lo dice") double amount,
            @JsonPropertyDescription("PEN, USD u otro codigo ISO; vacio si no se sabe") String currency,
            @JsonPropertyDescription("La periodicidad solo si el correo la dice; si no, UNKNOWN") Period frequency,
            AutoRenew autoRenew,
            @JsonPropertyDescription("YYYY-MM-DD solo si el correo da la fecha del proximo cobro o renovacion; vacio si no") String nextBillingDate,
            @JsonPropertyDescription("YYYY-MM-DD hasta cuando hay acceso tras cancelar o vencer; vacio si no") String accessEndsDate,
            @JsonPropertyDescription("YYYY-MM-DD en que termina la prueba gratis; vacio si no") String trialEndsDate,
            @JsonPropertyDescription("Citas que prueban una relacion recurrente o un cambio de estado") List<Quote> evidence,
            @JsonPropertyDescription("Citas que prueban que NO es recurrente (compra unica, pedido, promocion, boletin)") List<Quote> negativeEvidence,
            @JsonPropertyDescription("Una frase corta con el porque") String reasoning) {
    }
}
