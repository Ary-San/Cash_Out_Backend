package com.checkout.backend.savings.expense.dto;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ExpenseResponse {

    private Long id;

    private ExpenseCategory category;

    private BigDecimal amount;

    private LocalDate date;

    private String description;

    private LocalDateTime createdAt;

    /** "USD" si se pago en dolares; null si fue en soles. */
    private String originalCurrency;

    private BigDecimal originalAmount;

    private BigDecimal exchangeRate;

    /** Fichas que gano al anotarlo; solo viene al crear, en los listados es null. */
    private BigDecimal tokensEarned;

}
