package com.checkout.backend.savings.exchange;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * El tipo de cambio oficial del BCRP para pasar un gasto en dolares a soles. Se guarda en la base
 * uno por dia; si falta el del dia se pide al BCRP (a lo mas una vez por hora por fecha) y, si no
 * responde, se usa el ultimo conocido. Los bancos cobran con su propio tipo: esto es referencial.
 */
@Service
public class ExchangeRateService {

    private static final Logger log = LoggerFactory.getLogger(ExchangeRateService.class);
    /** Cuantos dias hacia atras se piden: cubre fines de semana largos y feriados. */
    private static final int LOOK_BACK_DAYS = 10;
    private static final long RETRY_SECONDS = 3600;

    public record Rate(LocalDate date, BigDecimal usdPen) {

        public BigDecimal toSoles(BigDecimal dollars) {
            return dollars.multiply(usdPen).setScale(2, RoundingMode.HALF_UP);
        }
    }

    private final ExchangeRateRepository rates;
    private final BcrpClient bcrp;
    private final Clock clock;
    /** Apagado en las pruebas: ninguna prueba sale a internet por el tipo de cambio. */
    private final boolean online;
    /** Guardar lo leido en su propia transaccion: quien pregunta puede estar en una de solo lectura. */
    private final TransactionTemplate ownTransaction;
    private final Map<LocalDate, Instant> lastTry = new ConcurrentHashMap<>();

    public ExchangeRateService(ExchangeRateRepository rates, BcrpClient bcrp, Clock clock, PlatformTransactionManager transactions,
                               @Value("${exchange.bcrp.enabled:true}") boolean online) {
        this.ownTransaction = new TransactionTemplate(transactions);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.rates = rates;
        this.bcrp = bcrp;
        this.clock = clock;
        this.online = online;
    }

    /** El tipo venta vigente ese dia: el publicado ese dia o el ultimo anterior. */
    public Optional<Rate> usdPen(LocalDate date) {
        Optional<ExchangeRate> known = rates.findFirstByRateDateLessThanEqualOrderByRateDateDesc(date);
        if (known.isEmpty() || !known.get().getRateDate().equals(date)) {
            refresh(date);
            known = rates.findFirstByRateDateLessThanEqualOrderByRateDateDesc(date);
        }
        return known.map(r -> new Rate(r.getRateDate(), r.getUsdPen()));
    }

    /** Para las pruebas: olvida a que fechas ya se le pregunto al BCRP. */
    void forgetAttempts() {
        lastTry.clear();
    }

    private void refresh(LocalDate date) {
        if (!online) {
            return;
        }
        Instant now = Instant.now(clock);
        Instant tried = lastTry.get(date);
        if (tried != null && tried.plusSeconds(RETRY_SECONDS).isAfter(now)) {
            return;
        }
        lastTry.put(date, now);
        try {
            Map<LocalDate, java.math.BigDecimal> fetched = bcrp.sellRates(date.minusDays(LOOK_BACK_DAYS), date);
            ownTransaction.executeWithoutResult(status -> fetched.forEach((day, value) -> {
                ExchangeRate rate = rates.findById(day).orElseGet(ExchangeRate::new);
                rate.setRateDate(day);
                rate.setUsdPen(value);
                rate.setFetchedAt(LocalDateTime.now(clock));
                rates.save(rate);
            }));
        } catch (RuntimeException e) {
            log.warn("No se pudo leer el tipo de cambio del BCRP para {}: {}", date, e.getMessage());
        }
    }
}
