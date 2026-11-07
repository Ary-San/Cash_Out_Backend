package com.checkout.backend.savings.exchange;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

/** La API publica de series del BCRP. Es una interfaz para reemplazarla en las pruebas. */
public interface BcrpClient {

    /** Tipo de cambio venta por dia habil entre esas fechas (los dias sin dato no vienen). */
    Map<LocalDate, BigDecimal> sellRates(LocalDate from, LocalDate to);
}
