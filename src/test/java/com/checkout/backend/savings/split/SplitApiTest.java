package com.checkout.backend.savings.split;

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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 3: cuentas compartidas con personas de fuera de la app. */
@SpringBootTest
@AutoConfigureMockMvc
class SplitApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String ana;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe");
        authed(ana, post("/api/v1/incomes"), "{\"amount\":1000,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}")
                .andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Pagué yo: se anota el gasto completo, cada 'me pagó' es un reembolso y se puede deshacer")
    void iPaidTheDinner() throws Exception {
        JsonNode bill = create("{\"title\":\"Cena del sábado\",\"category\":\"FOOD\",\"total\":100,\"paidByMe\":true,"
                + "\"people\":[{\"name\":\"Luis\",\"phone\":\"987 654 321\"},{\"name\":\"Pedro\"}]}");
        // 100 entre 3: el centimo que sobra va a mi parte.
        assertThat(bill.get("myShare").decimalValue()).isEqualByComparingTo("33.34");
        assertThat(bill.get("parts").get(0).get("share").decimalValue()).isEqualByComparingTo("33.33");
        assertThat(bill.get("parts").get(0).get("phone").asString()).isEqualTo("51987654321");
        assertThat(bill.get("parts").get(0).get("reminderUrl").asString())
                .startsWith("https://wa.me/51987654321?text=Hola%20Luis%2C%20qued%C3%B3%20pendiente%20S%2F%2033.33");
        assertThat(bill.get("parts").get(1).get("reminderUrl").isNull()).isTrue();
        assertThat(bill.get("pending").decimalValue()).isEqualByComparingTo("66.66");
        assertThat(balance()).isEqualByComparingTo("900");

        long id = bill.get("id").asLong();
        long luis = bill.get("parts").get(0).get("id").asLong();
        authed(ana, post("/api/v1/split-bills/" + id + "/parts/" + luis + "/paid"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(33.33))
                .andExpect(jsonPath("$.parts[0].status").value("PAID"))
                .andExpect(jsonPath("$.parts[0].reminderUrl").doesNotExist());
        assertThat(balance()).isEqualByComparingTo("933.33");
        assertThat(jdbc.queryForObject("SELECT source FROM incomes WHERE amount = 33.33", String.class)).isEqualTo("Reembolso de Luis");
        // Dos veces no crea dos reembolsos.
        authed(ana, post("/api/v1/split-bills/" + id + "/parts/" + luis + "/paid"), null).andExpect(status().isOk());
        assertThat(balance()).isEqualByComparingTo("933.33");

        authed(ana, delete("/api/v1/split-bills/" + id + "/parts/" + luis + "/paid"), null)
                .andExpect(jsonPath("$.parts[0].status").value("PENDING"));
        assertThat(balance()).isEqualByComparingTo("900");

        authed(ana, get("/api/v1/split-bills/balances"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].owesMe").value(33.33));
    }

    @Test
    @DisplayName("Pagó otro: debo mi parte hasta que le pago, y ahí se anota solo mi parte como gasto")
    void someoneElsePaid() throws Exception {
        JsonNode bill = create("{\"title\":\"Taxi al aeropuerto\",\"category\":\"TRANSPORT\",\"total\":60,\"paidByMe\":false,"
                + "\"payerIndex\":0,\"mode\":\"AMOUNT\",\"people\":[{\"name\":\"Luis\",\"amount\":40}]}");
        assertThat(bill.get("myShare").decimalValue()).isEqualByComparingTo("20");
        assertThat(bill.get("expenseId").isNull()).isTrue();
        assertThat(balance()).isEqualByComparingTo("1000");
        authed(ana, get("/api/v1/split-bills/balances"), null).andExpect(jsonPath("$[0].iOwe").value(20))
                .andExpect(jsonPath("$[0].net").value(-20));

        long id = bill.get("id").asLong();
        authed(ana, post("/api/v1/split-bills/" + id + "/settle"), null).andExpect(jsonPath("$.settled").value(true))
                .andExpect(jsonPath("$.pending").value(0));
        assertThat(balance()).isEqualByComparingTo("980");
        assertThat(jdbc.queryForObject("SELECT description FROM expenses", String.class))
                .isEqualTo("Mi parte de Taxi al aeropuerto (pagó Luis)");
        authed(ana, get("/api/v1/split-bills/balances"), null).andExpect(jsonPath("$.length()").value(0));

        authed(ana, delete("/api/v1/split-bills/" + id + "/settle"), null).andExpect(jsonPath("$.settled").value(false));
        assertThat(balance()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("Dividir un gasto ya anotado usa su total, una sola vez; los porcentajes tienen que cuadrar")
    void splitAnExistingExpense() throws Exception {
        long expense = JSON.readTree(authed(ana, post("/api/v1/expenses"), "{\"category\":\"LEISURE\",\"amount\":80,\"date\":\""
                + TODAY + "\",\"description\":\"Cine\"}").andReturn().getResponse().getContentAsString()).get("id").asLong();
        JsonNode bill = create("{\"expenseId\":" + expense + ",\"mode\":\"PERCENT\",\"people\":[{\"name\":\"Luis\",\"percent\":25}]}");
        assertThat(bill.get("title").asString()).isEqualTo("Cine");
        assertThat(bill.get("myShare").decimalValue()).isEqualByComparingTo("60");
        assertThat(bill.get("parts").get(0).get("share").decimalValue()).isEqualByComparingTo("20");
        // No se anoto un segundo gasto.
        assertThat(balance()).isEqualByComparingTo("920");

        authed(ana, post("/api/v1/split-bills"), "{\"expenseId\":" + expense + ",\"people\":[{\"name\":\"Pedro\"}]}")
                .andExpect(status().isConflict());
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":50,\"mode\":\"PERCENT\",\"people\":[{\"name\":\"A\",\"percent\":70},{\"name\":\"B\",\"percent\":40}]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":50,\"mode\":\"AMOUNT\",\"people\":[{\"name\":\"A\",\"amount\":60}]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":50,\"people\":[{\"name\":\"A\",\"phone\":\"abc\"}]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":50,\"paidByMe\":false,\"people\":[{\"name\":\"A\"}]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":50,\"people\":[]}").andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Las cuentas son de cada uno, y borrar una deja sus movimientos")
    void privacyAndDelete() throws Exception {
        JsonNode bill = create("{\"title\":\"Regalo\",\"category\":\"OTHER\",\"total\":90,\"people\":[{\"name\":\"Luis\"},{\"name\":\"luis\"}]}");
        long id = bill.get("id").asLong();
        // "Luis" y "luis" son la misma persona en los saldos.
        authed(ana, get("/api/v1/split-bills/balances"), null).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].owesMe").value(60)).andExpect(jsonPath("$[0].bills").value(2));

        String beto = register("beto@utec.edu.pe");
        authed(beto, get("/api/v1/split-bills/" + id), null).andExpect(status().isNotFound());
        authed(beto, delete("/api/v1/split-bills/" + id), null).andExpect(status().isNotFound());
        authed(beto, get("/api/v1/split-bills"), null).andExpect(jsonPath("$.length()").value(0));

        authed(ana, delete("/api/v1/split-bills/" + id), null).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM split_parts", Integer.class)).isZero();
    }

    @Test
    @DisplayName("La pista de la frase trae cuántos son y con quiénes")
    void hint() throws Exception {
        authed(ana, get("/api/v1/split-bills/hint").param("text", "cena 120 entre 4 con Ana, Luis y Pedro"), null)
                .andExpect(jsonPath("$.people").value(4))
                .andExpect(jsonPath("$.names[2]").value("Pedro"));
    }

    // ----------------------------------------------------------------------

    private JsonNode create(String body) throws Exception {
        return JSON.readTree(authed(ana, post("/api/v1/split-bills"), body).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
    }

    private BigDecimal balance() {
        return jdbc.queryForObject("SELECT current_balance FROM savings", BigDecimal.class);
    }

    private String register(String email) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    private ResultActions authed(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        request.header("Authorization", token);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request);
    }
}
