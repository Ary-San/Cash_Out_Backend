package com.checkout.backend.subscription;

import com.checkout.backend.assistant.detected.gmail.GmailClient;
import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.Subscription.Status;
import com.checkout.backend.subscription.SubscriptionRules.Event;
import com.checkout.backend.subscription.SubscriptionRules.EventType;
import com.checkout.backend.subscription.SubscriptionRules.Summary;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Las reglas fijas: Claude dice que paso en cada correo; el estado sale de las fechas. */
class SubscriptionRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);

    private static Event e(String service, EventType type, LocalDate date, String amount, Period period) {
        return new Event(service, "netflix.com", amount == null ? null : new BigDecimal(amount), "PEN", period, type, date);
    }

    @Test
    @DisplayName("Cobrada hace poco es activa, con su próximo cobro; si no llegó el cobro esperado, posiblemente vencida")
    void activeOrMaybeExpired() {
        Summary active = SubscriptionRules.summarize(List.of(
                e("Netflix", EventType.CHARGE, TODAY.minusDays(40), "44.90", Period.MONTHLY),
                e("NETFLIX.COM", EventType.CHARGE, TODAY.minusDays(10), "44.90", Period.MONTHLY)), TODAY).getFirst();
        assertThat(active.key()).isEqualTo("netflix");
        assertThat(active.status()).isEqualTo(Status.ACTIVE);
        assertThat(active.nextExpected()).isEqualTo(TODAY.minusDays(10).plusMonths(1));
        assertThat(active.evidence()).isEqualTo(2);

        Summary old = SubscriptionRules.summarize(List.of(e("Spotify", EventType.CHARGE, TODAY.minusDays(50), "20.90", Period.MONTHLY)), TODAY)
                .getFirst();
        assertThat(old.status()).isEqualTo(Status.MAYBE_EXPIRED);
        assertThat(old.lastEvent()).isEqualTo(EventType.CHARGE);
        assertThat(old.lastEventDate()).isEqualTo(TODAY.minusDays(50));
        assertThat(old.nextExpected()).isNull();

        Summary yearly = SubscriptionRules.summarize(List.of(e("iCloud", EventType.CHARGE, TODAY.minusDays(200), "120", Period.YEARLY)), TODAY)
                .getFirst();
        assertThat(yearly.status()).isEqualTo(Status.ACTIVE);
    }

    @Test
    @DisplayName("Una cancelación después del último cobro la cancela; un pago rechazado al final, PAYMENT_FAILED")
    void cancelledAndFailed() {
        assertThat(SubscriptionRules.summarize(List.of(
                e("Max", EventType.CHARGE, TODAY.minusDays(20), "29.90", Period.MONTHLY),
                e("Max", EventType.CANCELLED, TODAY.minusDays(5), null, Period.UNKNOWN)), TODAY).getFirst().status()).isEqualTo(Status.CANCELLED);
        assertThat(SubscriptionRules.summarize(List.of(
                e("Max", EventType.CANCELLED, TODAY.minusDays(60), null, Period.UNKNOWN),
                e("Max", EventType.CHARGE, TODAY.minusDays(3), "29.90", Period.MONTHLY)), TODAY).getFirst().status()).isEqualTo(Status.ACTIVE);
        assertThat(SubscriptionRules.summarize(List.of(
                e("Disney+", EventType.CHARGE, TODAY.minusDays(32), "25.90", Period.MONTHLY),
                e("Disney+", EventType.PAYMENT_FAILED, TODAY.minusDays(2), "25.90", Period.MONTHLY)), TODAY).getFirst().status())
                .isEqualTo(Status.PAYMENT_FAILED);
    }

    @Test
    @DisplayName("Sin Gmail: el mismo gasto con monto parecido cada ~mes es una suscripción; un gasto suelto no")
    void fromMovements() {
        List<Event> expenses = List.of(
                e("Gimnasio Smart Fit", EventType.CHARGE, TODAY.minusDays(62), "99", Period.UNKNOWN),
                e("Gimnasio Smart Fit", EventType.CHARGE, TODAY.minusDays(31), "99", Period.UNKNOWN),
                e("gimnasio smart fit", EventType.CHARGE, TODAY.minusDays(1), "105", Period.UNKNOWN),
                e("Menú", EventType.CHARGE, TODAY.minusDays(1), "12", Period.UNKNOWN),
                e("Menú", EventType.CHARGE, TODAY.minusDays(2), "13", Period.UNKNOWN));
        List<Summary> found = SubscriptionRules.summarize(SubscriptionRules.fromMovements(expenses), TODAY);
        assertThat(found).hasSize(1);
        assertThat(found.getFirst().period()).isEqualTo(Period.MONTHLY);
        assertThat(found.getFirst().status()).isEqualTo(Status.ACTIVE);
        assertThat(found.getFirst().amount()).isEqualByComparingTo("105");
    }

    @Test
    @DisplayName("Lo que responde Claude se valida: número de correo, servicio, monto y fecha futura")
    void validatesClaude() {
        List<GmailClient.Message> batch = List.of(new GmailClient.Message("m1", "Netflix <info@mailer.netflix.com>", "Tu recibo", Instant.now(), ""));
        assertThat(SubscriptionReader.toEvent(new SubscriptionReader.Item(1, "Netflix", 44.9, "PEN", Period.MONTHLY, EventType.CHARGE,
                TODAY.plusDays(5).toString()), batch, TODAY).date()).isEqualTo(TODAY);
        assertThat(SubscriptionReader.toEvent(new SubscriptionReader.Item(2, "Netflix", 44.9, "PEN", Period.MONTHLY, EventType.CHARGE,
                "2026-11-01"), batch, TODAY)).isNull();
        assertThat(SubscriptionReader.toEvent(new SubscriptionReader.Item(1, "x", 44.9, "PEN", Period.MONTHLY, EventType.CHARGE,
                "2026-11-01"), batch, TODAY)).isNull();
        assertThat(SubscriptionReader.domain("Netflix <info@mailer.netflix.com>")).isEqualTo("netflix.com");
        assertThat(SubscriptionReader.domain("Claro <facturas@claro.com.pe>")).isEqualTo("claro.com.pe");
    }
}
