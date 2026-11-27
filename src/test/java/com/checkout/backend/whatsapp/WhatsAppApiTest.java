package com.checkout.backend.whatsapp;

import com.checkout.backend.support.DatabaseCleaner;
import java.util.LinkedHashMap;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * WhatsApp de punta a punta, con mensajes firmados como los firma Twilio. Sin
 * ANTHROPIC_API_KEY en las pruebas, las frases las lee el parser de reglas.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.whatsapp.twilio-auth-token=token-de-prueba",
        "app.whatsapp.webhook-url=https://cashout.test/api/v1/whatsapp/twilio",
        "app.whatsapp.sandbox-join=palabra-clave"})
class WhatsAppApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String URL = "https://cashout.test/api/v1/whatsapp/twilio";
    private static final String PHONE = "+51999888777";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        JsonNode auth = JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana Torres\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString());
        token = "Bearer " + auth.get("accessToken").asString();
        mockMvc.perform(post("/api/v1/incomes").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":500,\"source\":\"Sueldo\",\"date\":\"" + java.time.LocalDate.now() + "\"}"));
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Se vincula mandando el codigo, se anota un gasto, se consulta el saldo y se deshace")
    void linkRecordAndUndo() throws Exception {
        JsonNode code = JSON.readTree(mockMvc.perform(post("/api/v1/whatsapp/link").header("Authorization", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.linked").value(false))
                .andExpect(jsonPath("$.joinText").value("join palabra-clave"))
                .andReturn().getResponse().getContentAsString());

        assertThat(whatsapp("hola, mi codigo es " + code.get("code").asString())).contains("¡Listo, Ana!");
        mockMvc.perform(get("/api/v1/whatsapp").header("Authorization", token))
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.phone").value("+51 9•• ••• 777"))
                .andExpect(jsonPath("$.code").doesNotExist());

        String recorded = whatsapp("taxi 12");
        assertThat(recorded).contains("Anoté").contains("Taxi: S/ 12.00 (Transporte)").contains("fichas").contains("DESHACER");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);

        assertThat(whatsapp("saldo")).contains("S/ 488.00 disponibles").contains("Fichas:");

        assertThat(whatsapp("Deshacer")).contains("borré");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isZero();
        assertThat(whatsapp("deshacer")).contains("No hay nada reciente");
    }

    @Test
    @DisplayName("Un numero sin vincular recibe como hacerlo, y un codigo inventado no vincula nada")
    void unknownNumber() throws Exception {
        assertThat(whatsapp("taxi 12")).contains("no está vinculado");
        assertThat(whatsapp("CO-123456")).contains("no es válido");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Sin una firma valida de Twilio no se atiende el mensaje")
    void badSignature() throws Exception {
        mockMvc.perform(form(Map.of("From", "whatsapp:" + PHONE, "Body", "taxi 12")).header("X-Twilio-Signature", "falsa"))
                .andExpect(status().isForbidden());
        mockMvc.perform(form(Map.of("From", "whatsapp:" + PHONE, "Body", "taxi 12")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("La respuesta va en TwiML y escapa lo que podria romper el XML")
    void twimlIsEscaped() {
        assertThat(WhatsAppController.twiml("a < b & \"c\"")).contains("<Message>a &lt; b &amp; &quot;c&quot;</Message>");
        assertThat(WhatsAppService.mask("+51999888777")).isEqualTo("+51 9•• ••• 777");
    }

    private String whatsapp(String body) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("From", "whatsapp:" + PHONE);
        params.put("Body", body);
        params.put("MessageSid", "SM123");
        String xml = mockMvc.perform(form(params)
                        .header("X-Twilio-Signature", TwilioSignature.sign("token-de-prueba", URL, params)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return xml.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"");
    }

    private static MockHttpServletRequestBuilder form(Map<String, String> params) {
        MockHttpServletRequestBuilder request = post("/api/v1/whatsapp/twilio").contentType(MediaType.APPLICATION_FORM_URLENCODED);
        params.forEach(request::param);
        return request;
    }

}
