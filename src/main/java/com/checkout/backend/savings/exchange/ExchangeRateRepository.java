package com.checkout.backend.savings.exchange;

import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ExchangeRateRepository extends JpaRepository<ExchangeRate, LocalDate> {

    /** El ultimo publicado hasta ese dia: fines de semana y feriados no hay tipo nuevo. */
    Optional<ExchangeRate> findFirstByRateDateLessThanEqualOrderByRateDateDesc(LocalDate date);
}
