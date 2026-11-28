package com.checkout.backend.user;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Eliminar la cuenta borra todo lo suyo, nada de nadie mas, y deja el correo libre. */
@SpringBootTest
@org.springframework.test.context.TestPropertySource(properties = "detected.auto-register=false")
@AutoConfigureMockMvc
class AccountDeletionApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();
    private static final String PASSWORD = "Secreto123!";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("No queda ninguna fila del usuario en ninguna tabla, y la otra persona conserva lo suyo")
    void deletesEverythingOfTheUserOnly() throws Exception {
        JsonNode ana = register("ana@utec.edu.pe");
        JsonNode beto = register("beto@utec.edu.pe");
        long anaId = ana.get("user").get("id").asLong();
        String anaToken = "Bearer " + ana.get("accessToken").asString();
        fillAccount(anaToken);
        fillAccount("Bearer " + beto.get("accessToken").asString());

        deleteMe(anaToken, PASSWORD).andExpect(status().isNoContent());

        for (String column : List.of("user_id", "host_id")) {
            for (String table : tablesWith(column)) {
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM \"" + table + "\" WHERE " + column + " = ?", Integer.class, anaId))
                        .as("filas de la cuenta eliminada en %s", table).isZero();
            }
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, anaId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM savings_goal_contributions", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("Despues de eliminarla, el mismo correo se registra de nuevo desde cero")
    void emailIsFreeAgain() throws Exception {
        JsonNode ana = register("ana@utec.edu.pe");
        fillAccount("Bearer " + ana.get("accessToken").asString());

        deleteMe("Bearer " + ana.get("accessToken").asString(), PASSWORD).andExpect(status().isNoContent());
        JsonNode again = register("ana@utec.edu.pe");

        assertThat(again.get("accessToken").asString()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT current_balance FROM savings", Double.class)).isZero();
    }

    @Test
    @DisplayName("Sin la contrasena correcta no se borra nada: un token de acceso no alcanza para destruir la cuenta")
    void needsThePasswordToDelete() throws Exception {
        JsonNode ana = register("ana@utec.edu.pe");
        String anaToken = "Bearer " + ana.get("accessToken").asString();
        fillAccount(anaToken);

        mockMvc.perform(delete("/api/v1/users/me").header("Authorization", anaToken))
                .andExpect(status().isBadRequest());
        deleteMe(anaToken, "Otra123!").andExpect(status().isUnauthorized());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, "ana@utec.edu.pe"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
    }

    private ResultActions deleteMe(String token, String password) throws Exception {
        return mockMvc.perform(delete("/api/v1/users/me").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + password + "\"}"));
    }

    private JsonNode register(String email) throws Exception {
        return JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
    }

    /** Un poco de todo: ingreso, gasto, meta con aporte, token del atajo y un pago detectado. */
    private void fillAccount(String token) throws Exception {
        send(token, "/api/v1/incomes", "{\"amount\":500,\"source\":\"Mesada\",\"date\":\"" + TODAY + "\"}");
        send(token, "/api/v1/expenses", "{\"category\":\"FOOD\",\"amount\":20,\"date\":\"" + TODAY + "\",\"description\":\"Menu\"}");
        long goal = JSON.readTree(send(token, "/api/v1/savings-goals",
                "{\"name\":\"Laptop\",\"targetAmount\":1000,\"deadline\":\"" + LocalDate.parse(TODAY).plusMonths(6) + "\"}")).get("id").asLong();
        send(token, "/api/v1/savings-goals/" + goal + "/contributions", "{\"amount\":50,\"source\":\"MANUAL\"}");
        String ingest = JSON.readTree(send(token, "/api/v1/ingest-token", "")).get("token").asString();
        mockMvc.perform(post("/api/v1/ingest").header("X-Cashout-Token", ingest).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"SHORTCUT\",\"text\":\"tottus 35.90 con tarjeta\",\"externalId\":\"run-1\"}"))
                .andExpect(status().isCreated());
    }

    private String send(String token, String url, String body) throws Exception {
        return mockMvc.perform(post(url).header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString();
    }

    private List<String> tablesWith(String column) {
        return jdbc.queryForList("SELECT table_name FROM information_schema.columns WHERE table_schema = 'PUBLIC' AND column_name = ?",
                String.class, column.toUpperCase());
    }
}
