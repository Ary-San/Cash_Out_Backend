package com.checkout.backend.assistant.classifier;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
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

/** Lo que dijo Claude que es un comercio, guardado para todos (es un dato del negocio, no de la persona). */
@Entity
@Table(name = "merchant_names")
@Getter
@Setter
@NoArgsConstructor
public class MerchantName {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "merchant_key", nullable = false, length = 80, unique = true)
    private String merchantKey;

    @Column(nullable = false, length = 80)
    private String name;

    @Column(length = 40)
    private String kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ExpenseCategory category;

    @Column(nullable = false, precision = 3, scale = 2)
    private BigDecimal confidence;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
