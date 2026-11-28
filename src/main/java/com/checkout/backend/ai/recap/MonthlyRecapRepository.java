package com.checkout.backend.ai.recap;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MonthlyRecapRepository extends JpaRepository<MonthlyRecap, Long> {

    Optional<MonthlyRecap> findByUserIdAndMonth(Long userId, String month);
}
