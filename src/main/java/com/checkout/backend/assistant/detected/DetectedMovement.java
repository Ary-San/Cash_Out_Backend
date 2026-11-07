package com.checkout.backend.assistant.detected;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/**
 * Un pago que llego solo (atajo de iPhone, correo del banco), ya pasado por el parser y el
 * clasificador, esperando que el usuario lo confirme. No se guarda el aviso completo: solo lo
 * que hace falta para la tarjeta y para emparejarlo con otro aviso del mismo pago.
 */
@Entity
@Table(name = "detected_movements",
        uniqueConstraints = @UniqueConstraint(name = "uk_detected_user_source_fingerprint",
                columnNames = {"user_id", "source", "fingerprint"}))
@Getter
@Setter
@NoArgsConstructor
public class DetectedMovement {

    public enum Source { SHORTCUT, EMAIL, NOTIFICATION }

    /** PENDING espera al usuario; MERGED es el mismo pago que otro aviso y queda unido a el. */
    public enum Status { PENDING, CONFIRMED, DISCARDED, MERGED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Source source;

    /** HMAC del id que trae la fuente (ver IngestFingerprint): el mismo aviso repetido choca aqui. */
    @Column(nullable = false, length = 64)
    private String fingerprint;

    /** INCOME o EXPENSE, segun el clasificador. */
    @Column(nullable = false, length = 10)
    private String kind;

    @Column(length = 255)
    private String description;

    /** null si el aviso no traia un monto que el parser entendiera: la tarjeta lo pide. */
    @Column(precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @Column(name = "payment_method", length = 20)
    private String paymentMethod;

    /** La categoria sugerida; null en un ingreso. */
    @Column(length = 30)
    private String category;

    @Column(nullable = false)
    private double confidence;

    /** Separados por coma: MISSING_AMOUNT, POSSIBLE_SAME_PAYMENT, POSSIBLE_MANUAL_DUPLICATE... */
    @Column(length = 255)
    private String warnings;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    /** Si es MERGED, el aviso al que quedo unido. */
    @Column(name = "merged_into_id")
    private Long mergedIntoId;

    /** La otra fuente que aviso del mismo pago ("tambien llego por correo"). */
    @Enumerated(EnumType.STRING)
    @Column(name = "also_from", length = 20)
    private Source alsoFrom;

    /** Si fue en dolares: su equivalente en soles con el tipo de cambio del BCRP de ese dia. */
    @Column(name = "amount_pen", precision = 19, scale = 2)
    private BigDecimal amountPen;

    @Column(name = "exchange_rate", precision = 10, scale = 4)
    private BigDecimal exchangeRate;

    /** El dia del tipo de cambio usado (el ultimo publicado hasta la fecha del pago). */
    @Column(name = "rate_date")
    private LocalDate rateDate;

    /** El gasto o el ingreso que se creo al confirmar. */
    @Column(name = "expense_id")
    private Long expenseId;

    @Column(name = "income_id")
    private Long incomeId;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** Identity is the primary key; two unsaved instances are only equal to themselves. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DetectedMovement other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Constant on purpose: the hash must not change when the id is assigned on persist. */
    @Override
    public int hashCode() {
        return DetectedMovement.class.hashCode();
    }
}
