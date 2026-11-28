package com.checkout.backend.subscription.engine;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Con el motor nuevo (el modo por defecto, tambien en AWS): lo que el sistema anterior
 * marco sin pruebas no se borra, pero queda por confirmar y no suma al total. Paso de
 * verdad: el total llegaba a S/ 17 000 al año sumando procesadores, pagos de tarjeta y
 * compras sueltas.
 */
@SpringBootTest
@AutoConfigureMockMvc
class SubscriptionSieModeApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Lima"));

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String token;
    private Long userId;

    @BeforeEach
    void setUp() throws Exception {
        token = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
        userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'ana@utec.edu.pe'", Long.class);
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    private void legacy(String key, String service, String amount, String period) {
        jdbc.update("INSERT INTO subscriptions (user_id, service_key, service, amount, currency, period, status, evidence_count, source, dismissed, "
                + "updated_at) VALUES (?, ?, ?, " + amount + ", 'PEN', ?, 'ACTIVE', 1, 'EMAIL', FALSE, CURRENT_TIMESTAMP)", userId, key, service, period);
    }

    @Test
    @DisplayName("Lo del sistema anterior queda por confirmar y no suma; un pago fijo con ritmo si suma, aparte")
    void legacyRowsDoNotCount() throws Exception {
        legacy("dlocal", "DLOCAL", "400.00", "MONTHLY");
        legacy("bcp tarjeta de credito", "BCP Tarjeta de Crédito", "359.51", "MONTHLY");
        legacy("oxxo independencia", "OXXO INDEPENDENCIA", "15.09", "UNKNOWN");
        for (int i = 2; i >= 0; i--) {
            jdbc.update("INSERT INTO expenses (user_id, category, amount, date, description, created_at) VALUES (?, 'SERVICES', 58.65, ?, ?, CURRENT_TIMESTAMP)",
                    userId, TODAY.minusMonths(i), "Pago de WIN Internet");
        }

        mockMvc.perform(get("/api/v1/subscriptions").header("Authorization", token)).andExpect(status().isOk())
                .andExpect(jsonPath("$.engine").value("SIE"))
                .andExpect(jsonPath("$.monthlyPen").value(0.0))
                .andExpect(jsonPath("$.yearlyPen").value(0.0))
                .andExpect(jsonPath("$.billsMonthlyPen").value(58.65));

        assertThat(jdbc.queryForList("SELECT service FROM subscriptions WHERE engine = 'LEGACY' AND requires_review AND NOT dismissed", String.class))
                .containsExactlyInAnyOrder("DLOCAL", "BCP Tarjeta de Crédito", "OXXO INDEPENDENCIA");
    }
}
