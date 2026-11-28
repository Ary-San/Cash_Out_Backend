package com.checkout.backend.savings.split;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SplitBillRepository extends JpaRepository<SplitBill, Long> {

    @EntityGraph(attributePaths = "parts")
    List<SplitBill> findByUserIdOrderByBillDateDescIdDesc(Long userId);

    @EntityGraph(attributePaths = "parts")
    Optional<SplitBill> findByIdAndUserId(Long id, Long userId);

    boolean existsByUserIdAndExpenseId(Long userId, Long expenseId);

    /** Las cuentas de otros donde aparezco como amigo de la app. */
    @EntityGraph(attributePaths = "parts")
    @Query("select distinct b from SplitBill b join b.parts p where p.friendUserId = :userId order by b.billDate desc")
    List<SplitBill> findWithFriend(@Param("userId") Long userId);
}
