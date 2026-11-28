package com.checkout.backend.savings.budget;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BudgetRepository extends JpaRepository<Budget, Long> {

    List<Budget> findByUserIdOrderByCategoryAsc(Long userId);

    Optional<Budget> findByUserIdAndCategory(Long userId, ExpenseCategory category);

    /** Lo gastado en una categoria entre dos fechas (inclusive), en soles. */
    @Query("""
            select coalesce(sum(e.amount), 0) from Expense e
            where e.user.id = :userId and e.category = :category and e.date between :from and :to
            """)
    BigDecimal spent(@Param("userId") Long userId, @Param("category") ExpenseCategory category,
                     @Param("from") LocalDate from, @Param("to") LocalDate to);

}
