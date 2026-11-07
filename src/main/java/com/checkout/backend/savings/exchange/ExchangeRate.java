package com.checkout.backend.savings.exchange;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Tipo de cambio venta del BCRP de un dia habil (S/ por US$). */
@Entity
@Table(name = "exchange_rates")
@Getter
@Setter
@NoArgsConstructor
public class ExchangeRate {

    @Id
    @Column(name = "rate_date")
    private LocalDate rateDate;

    @Column(name = "usd_pen", nullable = false, precision = 10, scale = 4)
    private BigDecimal usdPen;

    @Column(name = "fetched_at", nullable = false)
    private LocalDateTime fetchedAt;
}
