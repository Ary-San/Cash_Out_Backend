package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.Subscription.Status;
import com.checkout.backend.subscription.SubscriptionRules;
import com.checkout.backend.subscription.SubscriptionRules.Event;
import com.checkout.backend.subscription.SubscriptionRules.EventType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Constancias de pago de servicio del BCP: que se pago y, mes a mes, que es un pago fijo. */
class ServicePaymentTest {

    private static final String MAIL = """
            ENVIO AUTOMATICO - CONSTANCIA DE PAGO DE SERVICIO - BANCA MOVIL BCP
            Pagaste un servicio desde Banca Movil BCP
            LUZ DEL SUR
            Recibo 2026-11
            Monto pagado S/ 58.65
            """;

    @Test
    @DisplayName("La empresa tiene que estar en el correo; la descripción queda con el nombre bien escrito y lo que se pagó")
    void companyVerified() {
        BankNoticeReader.Service service = BankNoticeReader.verifiedService(
                new BankNoticeReader.ServicePaid("LUZ DEL SUR", "Recibo de luz", "noviembre 2026"), MAIL).orElseThrow();
        assertThat(service.description()).isEqualTo("Pago de Luz del Sur · recibo de luz (noviembre 2026)");
        // Una empresa que no aparece en el correo: no se usa.
        assertThat(BankNoticeReader.verifiedService(new BankNoticeReader.ServicePaid("Sedapal", "agua", null), MAIL)).isEmpty();
        assertThat(BankNoticeReader.titleCase("AGUA DE LA SIERRA")).isEqualTo("Agua de la Sierra");
        assertThat(BankNoticeReader.titleCase("UTEC")).isEqualTo("UTEC");
    }

    @Test
    @DisplayName("Pagarle a la misma empresa cada mes es un pago fijo, aunque el monto cambie (la luz no cuesta igual)")
    void monthlyServiceIsRecurring() {
        LocalDate today = LocalDate.of(2026, 11, 28);
        // Cada mes la descripcion trae su mes: igual es el mismo servicio.
        List<Event> payments = List.of(
                new Event("Pago de WIN Internet (septiembre 2026)", null, new BigDecimal("71.30"), "PEN", Period.UNKNOWN, EventType.CHARGE, today.minusDays(60)),
                new Event("Pago de WIN Internet (octubre 2026)", null, new BigDecimal("92.10"), "PEN", Period.UNKNOWN, EventType.CHARGE, today.minusDays(30)),
                new Event("Pago de WIN Internet (noviembre 2026)", null, new BigDecimal("58.65"), "PEN", Period.UNKNOWN, EventType.CHARGE, today));
        List<SubscriptionRules.Summary> found = SubscriptionRules.summarize(SubscriptionRules.fromMovements(payments), today);
        assertThat(found).hasSize(1);
        assertThat(found.getFirst().service()).isEqualTo("WIN Internet");
        assertThat(found.getFirst().period()).isEqualTo(Period.MONTHLY);
        assertThat(found.getFirst().status()).isEqualTo(Status.ACTIVE);
        assertThat(found.getFirst().amount()).isEqualByComparingTo("58.65");

        // Un gasto comun con montos tan distintos no pasa por fijo.
        List<Event> lunches = List.of(
                new Event("Chifa", null, new BigDecimal("20"), "PEN", Period.UNKNOWN, EventType.CHARGE, today.minusDays(30)),
                new Event("Chifa", null, new BigDecimal("45"), "PEN", Period.UNKNOWN, EventType.CHARGE, today));
        assertThat(SubscriptionRules.fromMovements(lunches)).isEmpty();
    }
}
