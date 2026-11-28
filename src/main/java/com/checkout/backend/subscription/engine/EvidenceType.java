package com.checkout.backend.subscription.engine;

/**
 * Las pruebas que el motor sabe pesar. Las primeras las cita Claude de un correo (y
 * se verifican contra el texto); las demas las calcula el backend.
 *
 * <p>El grupo marca que pruebas dicen lo mismo con otras palabras: dentro de un grupo
 * hay un tope, para no sumar como independientes cosas que vienen juntas (un "proximo
 * cobro el 18/12" ya implica una periodicidad).
 */
public enum EvidenceType {

    // Citadas de un correo: el proveedor lo dice.
    AUTO_RENEWAL(Group.CONTRACT, true),
    EXPLICIT_PERIOD(Group.CONTRACT, true),
    NEXT_BILLING_DATE(Group.CONTRACT, true),
    ACTIVE_PLAN(Group.CONTRACT, true),
    TRIAL_CONVERSION(Group.CONTRACT, true),
    /** Hechos que cambian el estado, no el puntaje. */
    CANCELLATION(Group.STATE, true),
    PAYMENT_FAILURE(Group.STATE, true),
    // Citadas de un correo: no es una relacion recurrente.
    ONE_TIME(Group.NEGATIVE, true),
    SINGLE_RECEIPT(Group.NEGATIVE, true),
    ORDER_OR_TRIP(Group.NEGATIVE, true),
    NEWSLETTER(Group.NEGATIVE, true),
    MARKETING(Group.NEGATIVE, true),

    // Calculadas por el backend.
    COMPATIBLE_PAYMENTS(Group.PAYMENTS, false),
    THREE_CYCLES(Group.PAYMENTS, false),
    /** Netflix, Spotify, un gimnasio: negocios que solo cobran por suscripcion. */
    KNOWN_SUBSCRIPTION_SERVICE(Group.CONTEXT, false),
    /** Restaurantes, taxis, minimarkets: comprar seguido ahi no es una suscripcion. */
    FREQUENT_PURCHASE_MERCHANT(Group.NEGATIVE, false),
    /** El correo trae instrucciones para la IA: sus pruebas no cuentan. */
    INJECTION_ATTEMPT(Group.NEGATIVE, false);

    public enum Group { CONTRACT, STATE, PAYMENTS, CONTEXT, NEGATIVE }

    private final Group group;
    private final boolean quoted;

    EvidenceType(Group group, boolean quoted) {
        this.group = group;
        this.quoted = quoted;
    }

    public Group group() {
        return group;
    }

    /** true si sale de una cita del correo (y por eso se verifica contra el texto). */
    public boolean quoted() {
        return quoted;
    }
}
