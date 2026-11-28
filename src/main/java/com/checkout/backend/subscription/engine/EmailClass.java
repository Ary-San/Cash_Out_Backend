package com.checkout.backend.subscription.engine;

/** Que es cada correo. Lo dice Claude; el backend decide que hacer con eso. */
public enum EmailClass {
    RECURRING_PAYMENT,
    SUBSCRIPTION_RENEWAL,
    SUBSCRIPTION_CREATED,
    SUBSCRIPTION_TRIAL,
    SUBSCRIPTION_CANCELLED,
    PAYMENT_FAILED,
    ONE_TIME_PURCHASE,
    USAGE_BASED_PAYMENT,
    MARKETING,
    NEWSLETTER,
    OTHER;

    /**
     * Si el correo puede crear o actualizar una relacion de facturacion recurrente.
     * Una compra unica, un pago por uso o una promocion nunca lo hacen.
     */
    public boolean billingRelationship() {
        return switch (this) {
            case RECURRING_PAYMENT, SUBSCRIPTION_RENEWAL, SUBSCRIPTION_CREATED, SUBSCRIPTION_TRIAL, SUBSCRIPTION_CANCELLED,
                 PAYMENT_FAILED -> true;
            default -> false;
        };
    }

    /** Un cobro que ya paso (sirve para medir la recurrencia). */
    public boolean paid() {
        return this == RECURRING_PAYMENT || this == SUBSCRIPTION_RENEWAL || this == SUBSCRIPTION_CREATED;
    }
}
