package com.checkout.backend.savings.split;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Una cuenta dividida con otras personas (la cena, el taxi, el regalo). Mi parte va
 * aqui; la de cada uno de los demas, en sus SplitPart.
 */
@Entity
@Table(name = "split_bills")
@Getter
@Setter
@NoArgsConstructor
public class SplitBill {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 80)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ExpenseCategory category;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal total;

    @Column(name = "my_share", nullable = false, precision = 12, scale = 2)
    private BigDecimal myShare;

    @Column(name = "paid_by_me", nullable = false)
    private boolean paidByMe;

    @Column(name = "bill_date", nullable = false)
    private LocalDate billDate;

    /** El gasto completo, cuando pague yo. Sin FK en la entidad: si se borra el gasto, la cuenta queda. */
    @Column(name = "expense_id")
    private Long expenseId;

    /** Mi parte, ya devuelta a quien pago. */
    @Column(name = "settled_expense_id")
    private Long settledExpenseId;

    @Column(name = "settled_at")
    private LocalDateTime settledAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "bill_id", nullable = false)
    @OrderBy("id")
    private List<SplitPart> parts = new ArrayList<>();

}
