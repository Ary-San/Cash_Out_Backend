package com.checkout.backend.assistant.detected;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Registro automatico: avisos con el token personal, las tres capas contra duplicados y la bandeja. */
@SpringBootTest
@org.springframework.test.context.TestPropertySource(properties = "detected.auto-register=false")
@AutoConfigureMockMvc
class DetectedApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    /** Hoy en Lima: la API no acepta gastos con fecha futura. */
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String session;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        session = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
        jdbc.update("UPDATE savings SET current_balance = 1000");
        token = body(mockMvc.perform(post("/api/v1/ingest-token").header("Authorization", session))
                .andExpect(status().isCreated())).get("token").asString();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("El token se muestra una sola vez, empieza con cot_ y solo se guarda su huella")
    void tokenIsShownOnce() throws Exception {
        assertThat(token).startsWith("cot_");
        mockMvc.perform(get("/api/v1/ingest-token").header("Authorization", session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.token").doesNotExist());
        assertThat(jdbc.queryForObject("SELECT token_hash FROM ingest_tokens", String.class)).hasSize(64).doesNotContain("cot_");
    }

    @Test
    @DisplayName("Un aviso con el token queda pendiente en la bandeja con lo que entendio el parser")
    void noticeGoesToTheInbox() throws Exception {
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", TODAY + "T13:05:00-05:00")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.result").value("CREATED"))
                .andExpect(jsonPath("$.amount").doesNotExist());

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].kind").value("EXPENSE"))
                .andExpect(jsonPath("$[0].description").value("Tottus (supermercado)"))
                .andExpect(jsonPath("$[0].amount").value(35.90))
                .andExpect(jsonPath("$[0].paymentMethod").value("CARD"))
                .andExpect(jsonPath("$[0].occurredAt").value(TODAY + "T13:05:00"))
                .andExpect(jsonPath("$[0].source").value("SHORTCUT"));
    }

    @Test
    @DisplayName("Sin token o con uno inventado, el aviso se rechaza")
    void rejectsWithoutAValidToken() throws Exception {
        mockMvc.perform(post("/api/v1/ingest").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"SHORTCUT\",\"text\":\"tottus 10\",\"externalId\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/ingest").header(DetectedController.TOKEN_HEADER, "cot_inventado")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"SHORTCUT\",\"text\":\"tottus 10\",\"externalId\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        assertThat(count()).isZero();
    }

    @Test
    @DisplayName("Capa 1: el mismo aviso repetido por la misma fuente se ignora")
    void sameNoticeTwiceIsIgnored() throws Exception {
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", null).andExpect(status().isCreated());
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("DUPLICATE"));

        assertThat(count()).isEqualTo(1);
    }

    @Test
    @DisplayName("Capa 2: el mismo pago por otra fuente minutos despues se une al primero")
    void samePaymentFromTwoSourcesIsMerged() throws Exception {
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", TODAY + "T13:05:00-05:00");
        ingest("EMAIL", "Consumo tottus la molina 35.90", "mail-9", TODAY + "T13:12:00-05:00")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").value("MERGED"));

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].alsoFrom").value("EMAIL"));
    }

    @Test
    @DisplayName("Capa 2: dos taxis iguales siguen siendo dos gastos, y lejos en el tiempo no se juntan")
    void pairingIsOneToOneAndTimeBound() throws Exception {
        ingest("SHORTCUT", "taxi 12 con tarjeta", "run-1", TODAY + "T08:00:00-05:00");
        ingest("SHORTCUT", "taxi 12 con tarjeta", "run-2", TODAY + "T08:05:00-05:00");
        ingest("EMAIL", "taxi 12", "mail-1", TODAY + "T08:03:00-05:00").andExpect(jsonPath("$.result").value("CREATED"));
        ingest("EMAIL", "taxi 12", "mail-2", TODAY + "T11:00:00-05:00").andExpect(jsonPath("$.result").value("CREATED"));

        // Con dos candidatos no se elige solo: se marca para que pregunte la tarjeta.
        assertThat(jdbc.queryForObject("SELECT warnings FROM detected_movements WHERE source = 'EMAIL' AND warnings IS NOT NULL",
                String.class)).contains("POSSIBLE_SAME_PAYMENT");
        assertThat(count()).isEqualTo(4);
    }

    @Test
    @DisplayName("Capa 3: si ya registro a mano el mismo monto ese dia, se avisa")
    void warnsAboutAManualDuplicate() throws Exception {
        mockMvc.perform(post("/api/v1/expenses").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                .content("{\"category\":\"FOOD\",\"amount\":35.90,\"date\":\"" + TODAY + "\",\"description\":\"Tottus\"}"))
                .andExpect(status().isCreated());
        ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", TODAY + "T13:05:00-05:00");

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$[0].warnings[0]").value("POSSIBLE_MANUAL_DUPLICATE"));
    }

    @Test
    @DisplayName("Confirmar crea el gasto y saca la tarjeta de la bandeja; no se confirma dos veces")
    void confirmCreatesTheExpense() throws Exception {
        long id = body(ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", TODAY + "T13:05:00-05:00")).get("id").asLong();
        String card = "{\"kind\":\"EXPENSE\",\"amount\":35.90,\"date\":\"" + TODAY + "\",\"description\":\"Tottus\",\"category\":\"FOOD\"}";

        mockMvc.perform(post("/api/v1/detected/" + id + "/confirm").header("Authorization", session)
                        .contentType(MediaType.APPLICATION_JSON).content(card))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("EXPENSE"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM detected_movements", String.class)).isEqualTo("CONFIRMED");
        mockMvc.perform(get("/api/v1/detected").header("Authorization", session)).andExpect(jsonPath("$.length()").value(0));

        mockMvc.perform(post("/api/v1/detected/" + id + "/confirm").header("Authorization", session)
                        .contentType(MediaType.APPLICATION_JSON).content(card))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("Descartar saca la tarjeta sin crear nada")
    void discardRemovesFromTheInbox() throws Exception {
        long id = body(ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", null)).get("id").asLong();

        mockMvc.perform(post("/api/v1/detected/" + id + "/discard").header("Authorization", session))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT status FROM detected_movements", String.class)).isEqualTo("DISCARDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Crear otro token invalida el anterior, y revocarlo corta los avisos")
    void rotateAndRevoke() throws Exception {
        String old = token;
        token = body(mockMvc.perform(post("/api/v1/ingest-token").header("Authorization", session))).get("token").asString();

        mockMvc.perform(post("/api/v1/ingest").header(DetectedController.TOKEN_HEADER, old).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"SHORTCUT\",\"text\":\"tottus 10\",\"externalId\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        ingest("SHORTCUT", "tottus 10 con tarjeta", "run-1", null).andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/ingest-token").header("Authorization", session)).andExpect(status().isNoContent());
        ingest("SHORTCUT", "tottus 10 con tarjeta", "run-2", null).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Nadie ve ni confirma los detectados de otra persona")
    void inboxIsPrivate() throws Exception {
        long id = body(ingest("SHORTCUT", "tottus 35.90 con tarjeta", "run-1", null)).get("id").asLong();
        String other = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Beto\",\"email\":\"beto@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();

        mockMvc.perform(get("/api/v1/detected").header("Authorization", other)).andExpect(jsonPath("$.length()").value(0));
        mockMvc.perform(post("/api/v1/detected/" + id + "/discard").header("Authorization", other)).andExpect(status().isNotFound());
    }

    private ResultActions ingest(String source, String text, String externalId, String occurredAt) throws Exception {
        String when = occurredAt == null ? "" : ",\"occurredAt\":\"" + occurredAt + "\"";
        return mockMvc.perform(post("/api/v1/ingest").header(DetectedController.TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"source\":\"" + source + "\",\"text\":\"" + text + "\",\"externalId\":\"" + externalId + "\"" + when + "}"));
    }

    private static JsonNode body(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private int count() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM detected_movements", Integer.class);
    }
}
