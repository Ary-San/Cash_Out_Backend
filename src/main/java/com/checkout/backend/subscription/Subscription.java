package com.checkout.backend.subscription;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import org.hibernate.annotations.ColumnDefault;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Una suscripcion detectada. Solo el servicio, el monto y las fechas: nada del correo. */
@Entity
@Table(name = "subscriptions", uniqueConstraints = @UniqueConstraint(name = "uk_subscriptions_service", columnNames = {"user_id", "service_key"}))
@Getter
@Setter
@NoArgsConstructor
public class Subscription {

    public enum Status { ACTIVE, MAYBE_EXPIRED, CANCELLED, PAYMENT_FAILED }

    public enum Period { MONTHLY, YEARLY, WEEKLY, QUARTERLY, SEMIANNUAL, UNKNOWN }

    public enum Source { EMAIL, MOVEMENTS }

    /** Una suscripcion (Netflix) o un pago fijo de un servicio (luz, internet): los dos se repiten, no son lo mismo. */
    public enum Kind { SUBSCRIPTION, RECURRING_BILL }

    /** El estado de la relacion, aparte del estado del cobro. */
    public enum Lifecycle { ACTIVE, CANCELLED, EXPIRED, POSSIBLY_EXPIRED, UNKNOWN }

    /** El estado del cobro: una suscripcion puede estar ACTIVE con el ultimo pago rechazado. */
    public enum Billing { PAID, PAYMENT_FAILED, PAST_DUE, TRIAL, UNKNOWN }

    public enum Confidence { HIGH, MEDIUM, LOW }

    /** Quien la detecto: el sistema anterior o el motor nuevo (SIE). */
    public enum Engine { LEGACY, SIE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** El nombre normalizado ("netflix"): la misma suscripcion venga de donde venga. */
    @Column(name = "service_key", nullable = false, length = 80)
    private String serviceKey;

    @Column(nullable = false, length = 80)
    private String service;

    @Column(name = "sender_domain", length = 120)
    private String senderDomain;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Period period;

    @Column(name = "last_charge_date")
    private LocalDate lastChargeDate;

    @Column(name = "next_expected_date")
    private LocalDate nextExpectedDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(name = "evidence_count", nullable = false)
    private int evidenceCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Source source;

    /** "No es una suscripcion": no se muestra ni se vuelve a sugerir. */
    @Column(nullable = false)
    private boolean dismissed;

    /** Cuando la persona dijo "ya la cancele". Un cobro posterior la reactiva. */
    @Column(name = "user_cancelled_at")
    private LocalDateTime userCancelledAt;

    /** El ultimo evento visto (CHARGE, RENEWAL_NOTICE...) y su fecha, aunque no sea un cobro. */
    @Column(name = "last_event", length = 16)
    private String lastEvent;

    @Column(name = "last_event_date")
    private LocalDate lastEventDate;

    /** El cobro por el que ya se aviso 3 dias antes (para no repetir). */
    @Column(name = "reminded_for")
    private LocalDate remindedFor;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    // --- Motor nuevo (SIE). En las filas del sistema anterior quedan vacios. ---

    @Column(length = 80)
    private String product;

    @Enumerated(EnumType.STRING)
    @Column(name = "subscription_type", nullable = false, length = 16)
    @ColumnDefault("'SUBSCRIPTION'")
    private Kind kind = Kind.SUBSCRIPTION;

    @Enumerated(EnumType.STRING)
    @Column(name = "subscription_status", length = 16)
    private Lifecycle lifecycle;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_status", length = 16)
    private Billing billing;

    /** De 0 a 100. */
    @Column
    private Integer confidence;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidence_level", length = 8)
    private Confidence confidenceLevel;

    /** No hay pruebas suficientes, o se contradicen: se muestra para que la persona decida. */
    @Column(name = "requires_review", nullable = false)
    @ColumnDefault("false")
    private boolean requiresReview;

    /** La persona dijo "es una suscripcion": se muestra como confirmada aunque el puntaje no alcance. */
    @Column(name = "user_confirmed", nullable = false)
    @ColumnDefault("false")
    private boolean userConfirmed;

    /** Cancelada pero con acceso hasta esta fecha (lo dice el proveedor). */
    @Column(name = "access_until")
    private LocalDate accessUntil;

    @Column(name = "trial_ends")
    private LocalDate trialEnds;

    @Column(name = "first_detected")
    private LocalDate firstDetected;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 8)
    @ColumnDefault("'LEGACY'")
    private Engine engine = Engine.LEGACY;

    /** Las pruebas (tipo, cita corta y fecha), en JSON: para explicar por que se detecto. */
    @Column(length = 4000)
    private String evidence;
}
