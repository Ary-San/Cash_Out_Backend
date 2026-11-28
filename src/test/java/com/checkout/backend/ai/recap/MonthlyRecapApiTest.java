package com.checkout.backend.ai.recap;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.YearMonth;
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
import tools.jackson.databind.json.JsonMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 5B: "Tu mes en Cash-Out". Las cifras las calcula el backend; sin clave de Claude no hay texto, pero si cifras. */
@SpringBootTest
@AutoConfigureMockMvc
class MonthlyRecapApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Lima"));
    private static final YearMonth MONTH = YearMonth.from(TODAY);

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String ana;

    @BeforeEach
    void setUp() throws Exception {
        ana = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Las cifras del mes: lo ahorrado, cada categoría con su parte y cómo cambió frente al mes anterior")
    void facts() throws Exception {
        String lastMonth = MONTH.minusMonths(1).atDay(5).toString();
        movement("incomes", "{\"amount\":2000,\"source\":\"Sueldo\",\"date\":\"" + lastMonth + "\"}");
        movement("expenses", "{\"category\":\"FOOD\",\"amount\":100,\"date\":\"" + lastMonth + "\",\"description\":\"Mercado\"}");
        movement("incomes", "{\"amount\":1000,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}");
        movement("expenses", "{\"category\":\"FOOD\",\"amount\":150,\"date\":\"" + TODAY + "\",\"description\":\"Mercado\"}");
        movement("expenses", "{\"category\":\"TRANSPORT\",\"amount\":50,\"date\":\"" + TODAY + "\",\"description\":\"Taxi\"}");

        authed(get("/api/v1/recaps").param("month", MONTH.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facts.income").value(1000))
                .andExpect(jsonPath("$.facts.expense").value(200))
                .andExpect(jsonPath("$.facts.savedPercent").value(80))
                .andExpect(jsonPath("$.facts.categories[0].name").value("Comida"))
                .andExpect(jsonPath("$.facts.categories[0].share").value(75))
                .andExpect(jsonPath("$.facts.categories[0].change").value(50))
                .andExpect(jsonPath("$.facts.categories[1].change").doesNotExist())
                .andExpect(jsonPath("$.facts.previousExpense").value(100))
                .andExpect(jsonPath("$.facts.tokensEarned").isNumber())
                .andExpect(jsonPath("$.recap").doesNotExist())
                .andExpect(jsonPath("$.available").value(false))
                .andExpect(jsonPath("$.canGenerate").value(false));

        // Sin clave de Claude: 503 con un mensaje que dice que las cifras sí están.
        authed(post("/api/v1/recaps").param("month", MONTH.toString())).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Tus cifras sí")));
    }

    @Test
    @DisplayName("Solo meses de este último año, y no se escribe un mes sin movimientos")
    void rules() throws Exception {
        authed(get("/api/v1/recaps").param("month", MONTH.plusMonths(1).toString())).andExpect(status().isBadRequest());
        authed(get("/api/v1/recaps").param("month", MONTH.minusMonths(13).toString())).andExpect(status().isBadRequest());
        authed(get("/api/v1/recaps").param("month", "noviembre")).andExpect(status().isBadRequest());
        authed(post("/api/v1/recaps").param("month", MONTH.minusMonths(2).toString())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("No hay movimientos")));
    }

    private void movement(String path, String body) throws Exception {
        authed(post("/api/v1/" + path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
    }

    private ResultActions authed(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header("Authorization", ana));
    }
}
