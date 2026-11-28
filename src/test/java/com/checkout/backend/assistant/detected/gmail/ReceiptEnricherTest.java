package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** El recibo del comercio completa lo que se compro; solo con productos que aparecen en el recibo. */
class ReceiptEnricherTest {

    private static final String RAPPI = """
            Rappi - Tu pedido fue entregado
            Bembos - Av. Larco
            1 x Combo Doble Queso
            1 x Papas medianas
            1 x Inca Kola 500 ml
            1 x Helado de vainilla
            Total pagado: S/ 42.90
            """;

    @Test
    @DisplayName("Rappi + Bembos: el local, los productos (hasta 3 y cuántos más) y nada que no esté en el recibo")
    void describesWhatWasBought() {
        ReceiptEnricher.Receipt receipt = new ReceiptEnricher.Receipt(true, "Bembos",
                List.of("Combo Doble Queso", "Papas medianas", "Inca Kola 500 ml", "Helado de vainilla", "Hamburguesa inventada"),
                ExpenseCategory.FOOD, 0.9);
        assertThat(ReceiptEnricher.describe("Rappi (delivery)", receipt, RAPPI))
                .contains("Rappi · Bembos: Combo Doble Queso, Papas medianas, Inca Kola 500 ml y 1 más");
    }

    @Test
    @DisplayName("Sin productos que estén en el recibo, o si no es un recibo, la descripción del banco se queda")
    void keepsTheBankDescriptionWhenUnsure() {
        assertThat(ReceiptEnricher.describe("Rappi (delivery)",
                new ReceiptEnricher.Receipt(true, "Bembos", List.of("Pizza familiar"), ExpenseCategory.FOOD, 0.9), RAPPI)).isEmpty();
        assertThat(ReceiptEnricher.describe("Rappi (delivery)",
                new ReceiptEnricher.Receipt(false, "Bembos", List.of("Papas medianas"), ExpenseCategory.FOOD, 0.9), RAPPI)).isEmpty();
        // El comercio que no aparece en el recibo no se agrega.
        assertThat(ReceiptEnricher.describe("Cineplanet",
                new ReceiptEnricher.Receipt(true, "Cinemark", List.of("Combo Doble Queso"), ExpenseCategory.LEISURE, 0.9), RAPPI))
                .contains("Cineplanet: Combo Doble Queso");
    }

    @Test
    @DisplayName("Busca los recibos de ese pago: mismo monto, esa fecha ± 1 día y sin los correos del banco")
    void searchesThatPayment() {
        String q = ReceiptEnricher.query(new BigDecimal("42.9"), LocalDate.of(2026, 11, 27), List.of("notificaciones@notificacionesbcp.com.pe"));
        assertThat(q).contains("\"42.90\" OR \"42,90\"").contains("-from:(notificaciones@notificacionesbcp.com.pe)").contains("after:").contains("before:");
    }
}
