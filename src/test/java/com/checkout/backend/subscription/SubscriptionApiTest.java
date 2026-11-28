package com.checkout.backend.subscription;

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
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 5C: suscripciones desde los movimientos, acciones del usuario y el aviso de 3 dias antes. */
@SpringBootTest
@AutoConfigureMockMvc
// El sistema anterior: sigue en el codigo para el modo legacy y para comparar en sombra.
@org.springframework.test.context.TestPropertySource(properties = "subscriptions.engine=legacy")
class SubscriptionApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Lima"));

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SubscriptionService service;

    private String ana;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe");
        authed(ana, post("/api/v1/incomes"), "{\"amount\":2000,\"source\":\"Sueldo\",\"date\":\"" + TODAY.minusMonths(3) + "\"}")
                .andExpect(status().isCreated());
        for (int i = 2; i >= 0; i--) {
            authed(ana, post("/api/v1/expenses"), "{\"category\":\"LEISURE\",\"amount\":44.90,\"date\":\"" + TODAY.minusMonths(i).minusDays(1)
                    + "\",\"description\":\"Netflix\"}").andExpect(status().isCreated());
        }
        authed(ana, post("/api/v1/expenses"), "{\"category\":\"FOOD\",\"amount\":12,\"date\":\"" + TODAY + "\",\"description\":\"Menú\"}")
                .andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Sin Gmail, los cobros repetidos en los movimientos aparecen como suscripción, con el total al mes")
    void fromMovements() throws Exception {
        authed(ana, get("/api/v1/subscriptions"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.subscriptions.length()").value(1))
                .andExpect(jsonPath("$.subscriptions[0].service").value("Netflix"))
                .andExpect(jsonPath("$.subscriptions[0].period").value("MONTHLY"))
                .andExpect(jsonPath("$.subscriptions[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.subscriptions[0].source").value("MOVEMENTS"))
                .andExpect(jsonPath("$.monthlyPen").value(44.9))
                .andExpect(jsonPath("$.yearlyPen").value(538.8));

        // Sin clave de Claude, buscar en los correos responde 503; meses fuera de 3/6/12, 400.
        authed(ana, post("/api/v1/subscriptions/scan").param("months", "12"), null).andExpect(status().isServiceUnavailable());
        authed(ana, post("/api/v1/subscriptions/scan").param("months", "5"), null).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("\"Ya la cancelé\" la deja cancelada aunque se vuelva a mirar; \"No es suscripción\" la esconde; son de cada uno")
    void userDecisions() throws Exception {
        long id = JSON.readTree(authed(ana, get("/api/v1/subscriptions"), null).andReturn().getResponse().getContentAsString())
                .get("subscriptions").get(0).get("id").asLong();
        String beto = register("beto@utec.edu.pe");
        authed(beto, post("/api/v1/subscriptions/" + id + "/cancelled"), null).andExpect(status().isNotFound());

        authed(ana, post("/api/v1/subscriptions/" + id + "/cancelled"), null).andExpect(jsonPath("$.status").value("CANCELLED"));
        authed(ana, get("/api/v1/subscriptions"), null).andExpect(jsonPath("$.subscriptions[0].status").value("CANCELLED"))
                .andExpect(jsonPath("$.monthlyPen").value(0));

        authed(ana, post("/api/v1/subscriptions/" + id + "/dismiss"), null).andExpect(status().isNoContent());
        authed(ana, get("/api/v1/subscriptions"), null).andExpect(jsonPath("$.subscriptions.length()").value(0));
    }

    @Test
    @DisplayName("Tres días antes del cobro esperado avisa en la campanita, una sola vez")
    void remindsThreeDaysBefore() throws Exception {
        authed(ana, get("/api/v1/subscriptions"), null).andExpect(status().isOk());
        jdbc.update("UPDATE subscriptions SET next_expected_date = ?", TODAY.plusDays(3));
        service.remindUpcoming();
        service.remindUpcoming();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE title = 'Netflix te cobra en 3 días'", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("Una suscripción de los correos (Spotify con pago rechazado) se pone al día con un cobro anotado después")
    void emailSubscriptionUpdatedByMovements() throws Exception {
        long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'ana@utec.edu.pe'", Long.class);
        jdbc.update("INSERT INTO subscriptions (user_id, service_key, service, currency, period, status, evidence_count, source, dismissed, "
                + "last_event, last_event_date, updated_at) VALUES (?, 'spotify', 'Spotify', 'PEN', 'MONTHLY', 'PAYMENT_FAILED', 2, 'EMAIL', FALSE, "
                + "'PAYMENT_FAILED', ?, ?)", userId, TODAY.minusDays(20), java.time.LocalDateTime.now());
        authed(ana, post("/api/v1/expenses"), "{\"category\":\"LEISURE\",\"amount\":20.90,\"date\":\"" + TODAY.minusDays(4)
                + "\",\"description\":\"Spotify Premium\"}").andExpect(status().isCreated());

        String body = authed(ana, get("/api/v1/subscriptions"), null).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        tools.jackson.databind.JsonNode spotify = null;
        for (tools.jackson.databind.JsonNode s : JSON.readTree(body).get("subscriptions")) {
            if ("Spotify".equals(s.get("service").asString())) spotify = s;
        }
        assertThat(spotify).isNotNull();
        assertThat(spotify.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(spotify.get("lastChargeDate").asString()).isEqualTo(TODAY.minusDays(4).toString());
        assertThat(spotify.get("nextExpectedDate").asString()).isEqualTo(TODAY.minusDays(4).plusMonths(1).toString());
        assertThat(spotify.get("lastEvent").asString()).isEqualTo("CHARGE");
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
