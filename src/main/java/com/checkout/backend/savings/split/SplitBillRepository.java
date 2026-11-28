package com.checkout.backend.savings.split;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SplitBillRepository extends JpaRepository<SplitBill, Long> {

    @EntityGraph(attributePaths = "parts")
    List<SplitBill> findByUserIdOrderByBillDateDescIdDesc(Long userId);

    @EntityGraph(attributePaths = "parts")
    Optional<SplitBill> findByIdAndUserId(Long id, Long userId);

    boolean existsByUserIdAndExpenseId(Long userId, Long expenseId);
}
