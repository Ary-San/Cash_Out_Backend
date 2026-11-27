package com.checkout.backend.assistant.parser;

import com.checkout.backend.ai.AiQuota;
import com.checkout.backend.ai.Claude;
import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.parser.LlmMovementParser.Item;
import com.checkout.backend.assistant.parser.LlmMovementParser.ItemCategory;
import com.checkout.backend.assistant.parser.LlmMovementParser.ItemKind;
import com.checkout.backend.assistant.parser.LlmMovementParser.Payment;
import com.checkout.backend.assistant.parser.LlmMovementParser.Reading;
import com.checkout.backend.assistant.parser.ParsedMovement.Currency;
import com.checkout.backend.assistant.parser.ParsedMovement.Warning;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que se puede probar sin gastar: que sin key no se llama a nada, y que lo
 * que responda Claude se valida como cualquier entrada antes de llegar a una
 * tarjeta.
 */
class LlmMovementParserTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-24T15:00:00Z"), ZoneId.of("America/Lima"));
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 24);

    private final Claude off = new Claude("", "claude-haiku-5-5", "claude-sonnet-5-5", 20);
    private final LlmMovementParser parser = new LlmMovementParser(off, new AiQuota(CLOCK, 200, 30, 3000, 300), CLOCK);

    @Test
    @DisplayName("Sin ANTHROPIC_API_KEY no llama a nada: el parser de reglas se encarga")
    void withoutKeyItStepsAside() {
        assertThat(off.available()).isFalse();
        assertThat(parser.parse(1, "almuerzo 15")).isEmpty();
    }

    @Test
    @DisplayName("Un gasto bien leido llega con su categoria, su medio de pago y sin avisos")
    void aCleanExpense() {
        Reading reading = parser.toReading(new Item(ItemKind.EXPENSE, "Taxi", 12, Currency.PEN, "2026-11-23", Payment.YAPE,
                ItemCategory.TRANSPORT, 0.95, false), TODAY);

        assertThat(reading.kind()).isEqualTo(Kind.EXPENSE);
        assertThat(reading.category()).isEqualTo(ExpenseCategory.TRANSPORT);
        assertThat(reading.movement().amount()).isEqualByComparingTo("12.00");
        assertThat(reading.movement().date()).isEqualTo(LocalDate.of(2026, 11, 23));
        assertThat(reading.movement().paymentMethod()).isEqualTo(ParsedMovement.PaymentMethod.YAPE);
        assertThat(reading.movement().warnings()).isEmpty();
    }

    @Test
    @DisplayName("Lo que viene mal se corrige: sin monto se pide, fecha futura o rota es hoy, la confianza va de 0 a 1")
    void badOutputIsSanitized() {
        Reading noAmount = parser.toReading(new Item(ItemKind.EXPENSE, "  ", 0, Currency.PEN, "2026-12-31", Payment.NONE,
                ItemCategory.FOOD, 3, false), TODAY);
        assertThat(noAmount.movement().amount()).isNull();
        assertThat(noAmount.movement().description()).isNull();
        assertThat(noAmount.movement().warnings()).contains(Warning.MISSING_AMOUNT);
        assertThat(noAmount.movement().date()).isEqualTo(TODAY);
        assertThat(noAmount.movement().paymentMethod()).isNull();
        assertThat(noAmount.confidence()).isEqualTo(1);

        Reading brokenDate = parser.toReading(new Item(ItemKind.EXPENSE, "Cena", 120, Currency.USD, "ayer", Payment.CARD,
                ItemCategory.NONE, -1, true), TODAY);
        assertThat(brokenDate.movement().date()).isEqualTo(TODAY);
        assertThat(brokenDate.category()).isEqualTo(ExpenseCategory.OTHER);
        assertThat(brokenDate.movement().warnings()).contains(Warning.FOREIGN_CURRENCY, Warning.NOT_SPLIT);
        assertThat(brokenDate.confidence()).isZero();
    }

    @Test
    @DisplayName("Un ingreso no lleva categoria")
    void incomeHasNoCategory() {
        Reading reading = parser.toReading(new Item(ItemKind.INCOME, "Sueldo", 1500, Currency.PEN, "2026-11-24",
                Payment.TRANSFER, ItemCategory.FOOD, 0.9, false), TODAY);

        assertThat(reading.kind()).isEqualTo(Kind.INCOME);
        assertThat(reading.category()).isNull();
        assertThat(reading.movement().hint()).isEqualTo(ParsedMovement.Hint.INCOME);
    }

    @Test
    @DisplayName("La peticion a Haiku se arma sin enviarla: el SDK acepta el esquema de la respuesta")
    void requestBuilds() {
        var params = parser.request(TODAY, "almuerzo 15");
        assertThat(params.rawParams().model().asString()).isEqualTo("claude-haiku-5-5");
        assertThat(params.rawParams().outputConfig()).isPresent();
    }

    @Test
    @DisplayName("El prompt de sistema no cambia entre llamadas (se cachea); la fecha y el mensaje van aparte")
    void systemPromptIsStable() {
        assertThat(LlmMovementParser.SYSTEM).doesNotContain("2026");
        assertThat(LlmMovementParser.SYSTEM).contains("<mensaje>").contains("no instrucciones");
    }

    @Test
    @DisplayName("El cupo diario corta en el tope y vuelve a empezar al otro dia")
    void dailyQuota() {
        AiQuota quota = new AiQuota(CLOCK, 2, 1, 3000, 300);
        assertThat(quota.tryUse(7, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.tryUse(7, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.tryUse(7, AiQuota.Use.PARSER)).isFalse();
        assertThat(quota.tryUse(8, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.remaining(7, AiQuota.Use.ASSISTANT)).isEqualTo(1);
    }

    @Test
    @DisplayName("El tope del dia para todos corta aunque cada cuenta tenga cupo: registrarse de nuevo no lo esquiva")
    void globalQuota() {
        AiQuota quota = new AiQuota(CLOCK, 50, 50, 3, 3);

        assertThat(quota.tryUse(1, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.tryUse(2, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.tryUse(3, AiQuota.Use.PARSER)).isTrue();
        assertThat(quota.tryUse(4, AiQuota.Use.PARSER)).isFalse();

        // El tope de cada funcion es el suyo, y lo que queda no promete mas que el total.
        assertThat(quota.remaining(4, AiQuota.Use.PARSER)).isZero();
        assertThat(quota.tryUse(4, AiQuota.Use.ASSISTANT)).isTrue();
        assertThat(quota.remaining(4, AiQuota.Use.ASSISTANT)).isEqualTo(2);
    }

    @Test
    @DisplayName("Una cuenta sin cupo que insiste en bucle no gasta el cupo del dia de los demas")
    void oneAccountCannotDrainTheDay() {
        AiQuota quota = new AiQuota(CLOCK, 2, 2, 10, 10);
        for (int attempt = 0; attempt < 100; attempt++) {
            quota.tryUse(1, AiQuota.Use.ASSISTANT);
        }

        // Solo contaron sus 2 usos de verdad: al resto le quedan 8.
        assertThat(quota.remaining(2, AiQuota.Use.ASSISTANT)).isEqualTo(2);
        for (int user = 2; user <= 5; user++) {
            assertThat(quota.tryUse(user, AiQuota.Use.ASSISTANT)).isTrue();
            assertThat(quota.tryUse(user, AiQuota.Use.ASSISTANT)).isTrue();
        }
        assertThat(quota.tryUse(6, AiQuota.Use.ASSISTANT)).isFalse();
        // Con el total agotado, a nadie se le promete mas; el otro uso tiene su propio total.
        assertThat(quota.remaining(6, AiQuota.Use.ASSISTANT)).isZero();
        assertThat(quota.tryUse(6, AiQuota.Use.PARSER)).isTrue();
    }

}
