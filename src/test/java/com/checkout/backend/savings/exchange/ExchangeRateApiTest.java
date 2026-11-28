package com.checkout.backend.savings.exchange;

import com.checkout.backend.support.DatabaseCleaner;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Un pago en dolares se pasa a soles con el tipo del BCRP y el gasto recuerda lo pagado en dolares. */
@SpringBootTest
@org.springframework.test.context.TestPropertySource(properties = "detected.auto-register=false")
@AutoConfigureMockMvc
@TestPropertySource(properties = "exchange.bcrp.enabled=true")
class ExchangeRateApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Lima"));

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ExchangeRateService exchange;
    @MockitoBean private BcrpClient bcrp;

    private String session;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        session = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
        token = JSON.readTree(mockMvc.perform(post("/api/v1/ingest-token").header("Authorization", session))
                .andReturn().getResponse().getContentAsString()).get("token").asString();
        mockMvc.perform(post("/api/v1/incomes").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":500,\"source\":\"Mesada\",\"date\":\"" + TODAY + "\"}")).andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        exchange.forgetAttempts();
    }

    @Test
    @DisplayName("El aviso en dolares trae su equivalente en soles; al confirmarlo el gasto queda en soles y recuerda los dolares")
    void convertsAndRemembersTheDollars() throws Exception {
        // Hoy el BCRP aun no publica: vale el ultimo dia habil.
        when(bcrp.sellRates(any(), any())).thenReturn(Map.of(TODAY.minusDays(1), new BigDecimal("3.452")));
        ingest("blizzard 80.97 dolares con tarjeta", TODAY);

        JsonNode detected = JSON.readTree(mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andReturn().getResponse().getContentAsString()).get(0);
        assertThat(detected.get("currency").asString()).isEqualTo("USD");
        assertThat(detected.get("amountPen").decimalValue()).isEqualByComparingTo("279.51");
        assertThat(detected.get("exchangeRate").decimalValue()).isEqualByComparingTo("3.452");
        assertThat(detected.get("rateDate").asString()).isEqualTo(TODAY.minusDays(1).toString());

        mockMvc.perform(post("/api/v1/detected/" + detected.get("id").asLong() + "/confirm").header("Authorization", session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"EXPENSE\",\"amount\":279.51,\"date\":\"" + TODAY + "\",\"description\":\"Blizzard\",\"category\":\"LEISURE\"}"))
                .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/expenses").param("currency", "USD").header("Authorization", session))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].amount").value(279.51))
                .andExpect(jsonPath("$.content[0].originalCurrency").value("USD"))
                .andExpect(jsonPath("$.content[0].originalAmount").value(80.97))
                .andExpect(jsonPath("$.content[0].exchangeRate").value(3.452));
        mockMvc.perform(get("/api/v1/expenses").param("currency", "PEN").header("Authorization", session))
                .andExpect(jsonPath("$.content.length()").value(0));
    }

    @Test
    @DisplayName("Si el BCRP no responde, el aviso igual entra en dolares, sin equivalente")
    void staysInDollarsWhenTheBcrpIsDown() throws Exception {
        when(bcrp.sellRates(any(), any())).thenThrow(new IllegalStateException("sin conexion"));
        ingest("steam 10.00 dolares con tarjeta", TODAY.minusDays(2));

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$[0].currency").value("USD"))
                .andExpect(jsonPath("$[0].amountPen").doesNotExist());
    }

    @Test
    @DisplayName("Registrar con una frase en dolares sugiere el monto en soles, y al confirmar el gasto recuerda los dolares")
    void phraseInDollarsIsConverted() throws Exception {
        when(bcrp.sellRates(any(), any())).thenReturn(Map.of(TODAY.minusDays(1), new BigDecimal("3.452")));

        mockMvc.perform(post("/api/v1/assistant/drafts").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"text\":\"netflix 12.99 dolares\"}"))
                .andExpect(jsonPath("$.drafts[0].currency").value("USD"))
                .andExpect(jsonPath("$.drafts[0].amountPen").value(44.84))
                .andExpect(jsonPath("$.drafts[0].exchangeRate").value(3.452));

        mockMvc.perform(post("/api/v1/assistant/confirm").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"EXPENSE\",\"amount\":44.84,\"date\":\"" + TODAY + "\",\"description\":\"Netflix\","
                                + "\"category\":\"LEISURE\",\"originalCurrency\":\"USD\",\"originalAmount\":12.99}"))
                .andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/expenses").param("currency", "USD").header("Authorization", session))
                .andExpect(jsonPath("$.content[0].amount").value(44.84))
                .andExpect(jsonPath("$.content[0].originalAmount").value(12.99))
                .andExpect(jsonPath("$.content[0].exchangeRate").value(3.452));
    }

    @Test
    @DisplayName("Un pago en dolares que entro sin tipo de cambio se convierte la siguiente vez que se mira la bandeja")
    void convertsLaterWhenTheRateArrives() throws Exception {
        when(bcrp.sellRates(any(), any())).thenThrow(new IllegalStateException("sin conexion"));
        ingest("steam 10.00 dolares con tarjeta", TODAY.minusDays(3));
        jdbc.update("INSERT INTO exchange_rates (rate_date, usd_pen, fetched_at) VALUES (?, 3.5, CURRENT_TIMESTAMP)", TODAY.minusDays(4));

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$[0].amountPen").value(35.00))
                .andExpect(jsonPath("$[0].exchangeRate").value(3.5));
    }

    @Test
    @DisplayName("El BCRP manda el JSON como texto (text/html): igual se lee")
    void readsTheBcrpBodyAsText() {
        assertThat(RestBcrpClient.parseText("""
                {"config":{"title":"Tipo de cambio"},"periods":[{"name":"05.Nov.26","values":["3.452"]},{"name":"06.Nov.26","values":["n.d."]}]}
                """)).containsExactly(Map.entry(LocalDate.of(2026, 11, 5), new BigDecimal("3.452")));
    }

    @Test
    @DisplayName("Las fechas del BCRP vienen como 05.Nov.26 y en espanol (Set, Dic); n.d. se ignora")
    void parsesBcrpPeriods() {
        assertThat(RestBcrpClient.date("05.Nov.26")).isEqualTo(LocalDate.of(2026, 11, 5));
        assertThat(RestBcrpClient.date("15.Set.26")).isEqualTo(LocalDate.of(2026, 9, 15));
        assertThat(RestBcrpClient.date("24.Dic.26")).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(RestBcrpClient.parse(Map.of("periods", java.util.List.of(
                Map.of("name", "05.Nov.26", "values", java.util.List.of("3.452")),
                Map.of("name", "06.Nov.26", "values", java.util.List.of("n.d."))))))
                .containsExactly(Map.entry(LocalDate.of(2026, 11, 5), new BigDecimal("3.452")));
    }

    private void ingest(String text, LocalDate day) throws Exception {
        mockMvc.perform(post("/api/v1/ingest").header("X-Cashout-Token", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"SHORTCUT\",\"text\":\"" + text + "\",\"externalId\":\"" + text + "\",\"occurredAt\":\""
                                + day + "T13:05:00-05:00\"}"))
                .andExpect(status().isCreated());
    }
}
