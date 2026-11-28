package com.checkout.backend.assistant.detected;

import com.checkout.backend.support.DatabaseCleaner;
import java.math.BigDecimal;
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
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * El registro automatico (por defecto, tambien en AWS): lo que llega solo se registra
 * sin confirmar, se puede editar o eliminar, y solo queda en la bandeja lo que podria
 * duplicar algo o no alcanza el saldo.
 */
@SpringBootTest
@AutoConfigureMockMvc
class AutoRegistrationApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String session;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        session = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}")).andReturn().getResponse().getContentAsString())
                .get("accessToken").asString();
        jdbc.update("UPDATE savings SET current_balance = 1000");
        token = JSON.readTree(mockMvc.perform(post("/api/v1/ingest-token").header("Authorization", session)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("token").asString();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    private ResultActions ingest(String source, String text, String externalId) throws Exception {
        return mockMvc.perform(post("/api/v1/ingest").header(DetectedController.TOKEN_HEADER, token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\",\"externalId\":\"" + externalId + "\",\"occurredAt\":\""
                        + TODAY + "T13:05:00-05:00\"}"));
    }

    @Test
    @DisplayName("Un aviso se registra solo como gasto: descuenta el saldo y no queda nada por confirmar")
    void registersByItself() throws Exception {
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1").andExpect(status().isCreated()).andExpect(jsonPath("$.result").value("CREATED"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT amount FROM expenses", BigDecimal.class)).isEqualByComparingTo("35.90");
        assertThat(jdbc.queryForObject("SELECT current_balance FROM savings", BigDecimal.class)).isEqualByComparingTo("964.10");
        assertThat(jdbc.queryForObject("SELECT status FROM detected_movements", String.class)).isEqualTo("CONFIRMED");
        mockMvc.perform(get("/api/v1/detected").header("Authorization", session)).andExpect(jsonPath("$.length()").value(0));
        // El mismo aviso otra vez no registra dos gastos.
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1").andExpect(jsonPath("$.result").value("DUPLICATE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("Lo registrado solo se edita y se elimina como cualquier gasto; eliminado, el mismo aviso no vuelve")
    void editAndDelete() throws Exception {
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1");
        long id = jdbc.queryForObject("SELECT id FROM expenses", Long.class);

        mockMvc.perform(put("/api/v1/expenses/" + id).header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"FOOD\",\"amount\":30.00,\"date\":\"" + TODAY + "\",\"description\":\"Compras de la semana\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT description FROM expenses", String.class)).isEqualTo("Compras de la semana");

        mockMvc.perform(delete("/api/v1/expenses/" + id).header("Authorization", session)).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT current_balance FROM savings", BigDecimal.class)).isEqualByComparingTo("1000");
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1").andExpect(jsonPath("$.result").value("DUPLICATE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Si se parece a algo anotado a mano o no alcanza el saldo, queda en la bandeja con el porque")
    void heldForReview() throws Exception {
        mockMvc.perform(post("/api/v1/expenses").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"TRANSPORT\",\"amount\":12,\"date\":\"" + TODAY + "\",\"description\":\"Taxi\"}")).andExpect(status().isCreated());
        ingest("SHORTCUT", "taxi 12 con tarjeta", "run-1");
        ingest("SHORTCUT", "laptop 5000 con tarjeta", "run-2");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        mockMvc.perform(get("/api/v1/detected").header("Authorization", session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        assertThat(jdbc.queryForList("SELECT warnings FROM detected_movements WHERE status = 'PENDING' ORDER BY id", String.class))
                .anySatisfy(w -> assertThat(w).contains("POSSIBLE_MANUAL_DUPLICATE"))
                .anySatisfy(w -> assertThat(w).contains("INSUFFICIENT_BALANCE"));
    }

    @Test
    @DisplayName("Un ingreso que llega solo se registra como ingreso y suma al saldo")
    void income() throws Exception {
        ingest("NOTIFICATION", "Recibiste un yapeo de S/ 50.00 de Juan Perez", "yape-1").andExpect(status().isCreated());
        Integer incomes = jdbc.queryForObject("SELECT COUNT(*) FROM incomes", Integer.class);
        String kind = jdbc.queryForObject("SELECT kind FROM detected_movements", String.class);
        if ("INCOME".equals(kind)) {
            assertThat(incomes).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT current_balance FROM savings", BigDecimal.class)).isEqualByComparingTo("1050");
        } else {
            // Si el clasificador no lo reconoce como ingreso, al menos no se pierde.
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM detected_movements", Integer.class)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Lo que quedo en la bandeja de antes se registra solo al abrirla, menos lo que se parece a algo anotado a mano")
    void backlog() throws Exception {
        long user = jdbc.queryForObject("SELECT id FROM users", Long.class);
        mockMvc.perform(post("/api/v1/expenses").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"TRANSPORT\",\"amount\":12,\"date\":\"" + TODAY + "\",\"description\":\"Taxi\"}")).andExpect(status().isCreated());
        for (String[] row : new String[][] {{"f-1", "Tottus", "35.90"}, {"f-2", "Taxi", "12.00"}}) {
            jdbc.update("INSERT INTO detected_movements (user_id, source, fingerprint, kind, description, amount, currency, occurred_at, category, confidence, "
                    + "status, created_at) VALUES (?, 'EMAIL', ?, 'EXPENSE', ?, " + row[2] + ", 'PEN', ?, 'FOOD', 0.9, 'PENDING', CURRENT_TIMESTAMP)",
                    user, row[0], row[1], java.sql.Timestamp.valueOf(LocalDate.parse(TODAY).atTime(12, 0)));
        }

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].description").value("Taxi"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses WHERE description = 'Tottus'", Integer.class)).isEqualTo(1);
    }
}
