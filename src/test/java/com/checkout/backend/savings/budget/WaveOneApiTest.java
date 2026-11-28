package com.checkout.backend.savings.budget;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 1: presupuestos con sus avisos, el centro de avisos y exportar el mes. */
@SpringBootTest
@AutoConfigureMockMvc
class WaveOneApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String ana;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe");
        authed(ana, post("/api/v1/incomes"), "{\"amount\":2000,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}")
                .andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Al 80 % y al 100 % del presupuesto avisa en la campanita, una sola vez por mes y categoria")
    void budgetAlerts() throws Exception {
        authed(ana, put("/api/v1/budgets/food"), "{\"amount\":100}").andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Comida")).andExpect(jsonPath("$.spent").value(0));

        expense(ana, "FOOD", "50", "Menú");
        assertThat(unread(ana)).isZero();
        expense(ana, "FOOD", "35", "Chifa");
        assertThat(unread(ana)).isEqualTo(1);
        expense(ana, "FOOD", "1", "Galletas");
        assertThat(unread(ana)).isEqualTo(1);
        expense(ana, "FOOD", "20", "Pollo");
        expense(ana, "FOOD", "5", "Gaseosa");
        expense(ana, "TRANSPORT", "500", "Sin presupuesto: no avisa");
        assertThat(unread(ana)).isEqualTo(2);

        JsonNode inbox = JSON.readTree(authed(ana, get("/api/v1/notifications"), null).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("content");
        assertThat(inbox.get(0).get("title").asString()).isEqualTo("Llegaste a tu presupuesto de Comida");
        assertThat(inbox.get(0).get("body").asString()).contains("S/ 106.00 de S/ 100.00");
        assertThat(inbox.get(1).get("title").asString()).isEqualTo("Vas en el 85 % de tu presupuesto de Comida");
        assertThat(inbox.get(1).get("type").asString()).isEqualTo("BUDGET");

        JsonNode budgets = JSON.readTree(authed(ana, get("/api/v1/budgets"), null).andReturn().getResponse().getContentAsString());
        assertThat(budgets.get(0).get("spent").decimalValue()).isEqualByComparingTo("111");
        assertThat(budgets.get(0).get("remaining").decimalValue()).isEqualByComparingTo("0");
        assertThat(budgets.get(0).get("share").decimalValue()).isEqualByComparingTo("1.11");

        // Leer uno y despues todos.
        authed(ana, post("/api/v1/notifications/" + inbox.get(0).get("id").asLong() + "/read"), null).andExpect(status().isNoContent());
        assertThat(unread(ana)).isEqualTo(1);
        authed(ana, post("/api/v1/notifications/read-all"), null).andExpect(jsonPath("$.read").value(1));
        assertThat(unread(ana)).isZero();
    }

    @Test
    @DisplayName("Los presupuestos validan el monto y la categoria, y se borran; los avisos son de cada uno")
    void budgetRulesAndPrivacy() throws Exception {
        authed(ana, put("/api/v1/budgets/food"), "{\"amount\":0}").andExpect(status().isBadRequest());
        authed(ana, put("/api/v1/budgets/food"), "{\"amount\":10.555}").andExpect(status().isBadRequest());
        authed(ana, put("/api/v1/budgets/viajes"), "{\"amount\":10}").andExpect(status().isNotFound());
        authed(ana, put("/api/v1/budgets/leisure"), "{\"amount\":80}").andExpect(status().isOk());
        authed(ana, put("/api/v1/budgets/leisure"), "{\"amount\":120}").andExpect(jsonPath("$.limit").value(120));
        authed(ana, delete("/api/v1/budgets/leisure"), null).andExpect(status().isNoContent());
        authed(ana, delete("/api/v1/budgets/leisure"), null).andExpect(status().isNotFound());

        // Bajar el presupuesto por debajo de lo ya gastado avisa enseguida.
        expense(ana, "HEALTH", "90", "Farmacia");
        authed(ana, put("/api/v1/budgets/health"), "{\"amount\":50}").andExpect(status().isOk());
        assertThat(unread(ana)).isEqualTo(1);

        String beto = register("beto@utec.edu.pe");
        long anaNotification = JSON.readTree(authed(ana, get("/api/v1/notifications"), null).andReturn().getResponse()
                .getContentAsString()).get("content").get(0).get("id").asLong();
        authed(beto, post("/api/v1/notifications/" + anaNotification + "/read"), null).andExpect(status().isNotFound());
        assertThat(unread(beto)).isZero();
    }

    @Test
    @DisplayName("El CSV del mes abre en Excel con tildes y sin ejecutar formulas escondidas en una descripcion")
    void exportCsv() throws Exception {
        expense(ana, "FOOD", "25.50", "=HYPERLINK(\\\"https://x.example\\\",\\\"Premio\\\")");
        expense(ana, "LEISURE", "40", "Cine \\\"Avengers\\\"");
        String month = TODAY.substring(0, 7);

        String csv = authed(ana, get("/api/v1/movements/export").param("month", month), null)
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"cash-out-" + month + ".csv\""))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(csv).startsWith("﻿Fecha,Tipo,Categoría,Descripción,Monto (S/)");
        assertThat(csv).contains("\"'=HYPERLINK(\"\"https://x.example\"\",\"\"Premio\"\")\"");
        assertThat(csv).contains("\"Cine \"\"Avengers\"\"\"");
        assertThat(csv).contains(",Gasto,\"Comida\",").contains(",Ingreso,");
        assertThat(csv.split("\r\n")).hasSize(4);

        authed(ana, get("/api/v1/movements/export").param("month", "noviembre"), null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("El reporte del mes trae los totales, el gasto por categoria con su presupuesto y los movimientos")
    void report() throws Exception {
        authed(ana, put("/api/v1/budgets/food"), "{\"amount\":300}").andExpect(status().isOk());
        expense(ana, "FOOD", "120", "Super");
        expense(ana, "TRANSPORT", "30", "Taxi");

        authed(ana, get("/api/v1/movements/report"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.income").value(2000))
                .andExpect(jsonPath("$.expense").value(150))
                .andExpect(jsonPath("$.net").value(1850))
                .andExpect(jsonPath("$.categories[0].name").value("Comida"))
                .andExpect(jsonPath("$.categories[0].limit").value(300))
                .andExpect(jsonPath("$.categories[1].limit").doesNotExist())
                .andExpect(jsonPath("$.movements.length()").value(3));
    }

    // ----------------------------------------------------------------------

    private String register(String email) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    private void expense(String token, String category, String amount, String description) throws Exception {
        authed(token, post("/api/v1/expenses"), "{\"category\":\"" + category + "\",\"amount\":" + amount + ",\"date\":\""
                + TODAY + "\",\"description\":\"" + description + "\"}").andExpect(status().isCreated());
    }

    private long unread(String token) throws Exception {
        return JSON.readTree(authed(token, get("/api/v1/notifications/unread-count"), null).andReturn().getResponse()
                .getContentAsString()).get("unread").asLong();
    }

    private ResultActions authed(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        request.header("Authorization", token);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request);
    }

}
