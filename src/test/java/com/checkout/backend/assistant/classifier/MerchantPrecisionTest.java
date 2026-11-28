package com.checkout.backend.assistant.classifier;

import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.detected.gmail.BankNoticeReaderTestAccess;
import com.checkout.backend.assistant.parser.ParsedMovement.Hint;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Precision: la categoria la define el negocio (no el lugar) y lo que lee Claude se verifica contra el correo. */
class MerchantPrecisionTest {

    private final KeywordClassifier keywords = new KeywordClassifier();

    private ExpenseCategory category(String text) {
        return keywords.classify(new ClassificationInput(1L, text, Hint.EXPENSE, null, null)).orElseThrow().category();
    }

    @Test
    @DisplayName("El negocio manda sobre el lugar: Listo UTEC es comida, la pensión de UTEC es educación")
    void businessNotPlace() {
        assertThat(category("LISTO UTEC")).isEqualTo(ExpenseCategory.FOOD);
        assertThat(category("listo utec 8.50")).isEqualTo(ExpenseCategory.FOOD);
        assertThat(category("MADAM TUSAN JOCKEY")).isEqualTo(ExpenseCategory.FOOD);
        assertThat(category("Inkafarma del Jockey")).isEqualTo(ExpenseCategory.HEALTH);
        assertThat(category("DLC*UBER EATS")).isEqualTo(ExpenseCategory.FOOD);
        assertThat(category("DLC*UBER RIDES")).isEqualTo(ExpenseCategory.TRANSPORT);
        assertThat(category("McDonald's Larcomar")).isEqualTo(ExpenseCategory.FOOD);
        assertThat(category("Pago pension UTEC")).isEqualTo(ExpenseCategory.EDUCATION);
        assertThat(category("Metropolitano")).isEqualTo(ExpenseCategory.TRANSPORT);
    }

    @Test
    @DisplayName("La descripción dice qué es: Listo (minimarket), Madam Tusan (restaurante)")
    void descriptions() {
        assertThat(MerchantDirectory.find("LISTO UTEC").orElseThrow().display()).isEqualTo("Listo (minimarket)");
        assertThat(MerchantDirectory.find("MADAM TUSAN JOCKEY").orElseThrow().display()).isEqualTo("Madam Tusan (restaurante)");
        assertThat(MerchantDirectory.find("Rapyd*CINEPLANET").orElseThrow().display()).isEqualTo("Cineplanet");
        assertThat(MerchantDirectory.find("Almuerzo con amigos")).isEmpty();
    }

    @Test
    @DisplayName("Lo de Claude sobre un comercio se valida: no puede inventar otro nombre ni pasar de 0.9")
    void claudeMerchantChecked() {
        MerchantService.Resolved ok = MerchantService.checked("BOTICA SAN JOSE 0123",
                new MerchantService.Identified("Botica San José", "farmacia", ExpenseCategory.HEALTH, 0.99));
        assertThat(ok.name()).isEqualTo("Botica San José");
        assertThat(ok.confidence()).isEqualTo(0.9);
        assertThat(ok.display()).isEqualTo("Botica San José (farmacia)");
        MerchantService.Resolved invented = MerchantService.checked("POLLERIA EL DORADO",
                new MerchantService.Identified("KFC", "comida rápida", ExpenseCategory.FOOD, 0.8));
        assertThat(invented.name()).isEqualTo("Polleria El Dorado");
        assertThat(MerchantService.key("MADAM TUSAN JOCKEY PLAZA 123")).isEqualTo("madam tusan");
    }

    @Test
    @DisplayName("Un aviso del banco leído por Claude solo vale si el monto está escrito tal cual en el correo")
    void bankNoticeVerified() {
        String mail = "Interbank\nHas realizado un consumo de S/ 1,234.50 en SAGA FALABELLA con tu tarjeta.";
        assertThat(BankNoticeReaderTestAccess.read(true, "EXPENSE", 1234.50, "PEN", "SAGA FALABELLA", mail))
                .contains("consumo 1234.50 soles|SAGA FALABELLA");
        // Monto que no esta en el correo: se descarta.
        assertThat(BankNoticeReaderTestAccess.read(true, "EXPENSE", 1243.50, "PEN", "SAGA FALABELLA", mail)).isNull();
        // Comercio que no esta en el correo: se queda el movimiento sin ese comercio.
        assertThat(BankNoticeReaderTestAccess.read(true, "EXPENSE", 1234.50, "PEN", "Ripley", mail)).contains("|Consumo con tarjeta");
        // Lo que Claude dice que no es movimiento (pagar su tarjeta, publicidad), no entra.
        assertThat(BankNoticeReaderTestAccess.read(false, "EXPENSE", 1234.50, "PEN", "", mail)).isNull();
        String yape = "Yape\nTe yapearon S/ 25 desde Ana Torres";
        assertThat(BankNoticeReaderTestAccess.read(true, "INCOME", 25, "PEN", "Ana Torres", yape)).contains("me depositaron 25.00 soles|Ana Torres");
        assertThat(BankNoticeReaderTestAccess.amount(new BigDecimal("80.97"), "Total del consumo $ 80,97")).isTrue();
        assertThat(BankNoticeReaderTestAccess.amount(new BigDecimal("80.97"), "Total del consumo $ 180.97")).isFalse();
    }

    @Test
    @DisplayName("Un ingreso no se manda a identificar comercio")
    void incomeSkipsMerchant() {
        MerchantClassifier classifier = new MerchantClassifier(null);
        assertThat(classifier.classify(new ClassificationInput(1L, "Sueldo", Hint.INCOME, "Sueldo", null))).isEmpty();
        assertThat(keywords.classify(new ClassificationInput(1L, "Tambo", Hint.EXPENSE, null, null)).orElseThrow().kind())
                .isEqualTo(Kind.EXPENSE);
    }
}
