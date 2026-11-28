package com.checkout.backend.savings.split;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** La parte de una persona (de fuera de la app) en una cuenta compartida. */
@Entity
@Table(name = "split_parts")
@Getter
@Setter
@NoArgsConstructor
public class SplitPart {

    public enum Status { PENDING, PAID }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 60)
    private String name;

    /** Solo digitos, con codigo de pais (51...). Opcional: sirve para el recordatorio por WhatsApp. */
    @Column(length = 15)
    private String phone;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal share;

    /** Pago la cuenta (cuando no fui yo). */
    @Column(nullable = false)
    private boolean payer;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status = Status.PENDING;

    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @Column(name = "reimbursement_income_id")
    private Long reimbursementIncomeId;

    /** Si la persona es un amigo de la app: ve su parte en su app y puede avisar que ya pago. */
    @Column(name = "friend_user_id")
    private Long friendUserId;

    /** Ultima vez que el amigo aviso o recordo (una vez al dia). */
    @Column(name = "nudged_at")
    private LocalDateTime nudgedAt;

}
