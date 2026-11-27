package com.checkout.backend.user.twofactor;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.Instant;
import java.time.LocalDateTime;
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

/**
 * Los accesos que no son sesiones (WhatsApp, atajo, Gmail): con verificacion en dos
 * pasos, crearlos pide el codigo; se listan junto a las sesiones, se quitan, y
 * "Cerrar todas las demas" corta WhatsApp y el atajo.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ConnectionsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "Secreto123!";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TwoFactorChallenges challenges;

    private String token;
    private long anaId;
    private byte[] secret;

    @BeforeEach
    void setUp() throws Exception {
        JsonNode ana = JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        token = "Bearer " + ana.get("accessToken").asString();
        anaId = ana.get("user").get("id").asLong();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        challenges.clear();
    }

    @Test
    @DisplayName("Sin 2FA, vincular WhatsApp y crear el atajo no piden nada mas")
    void withoutTwoFactor() throws Exception {
        authed(post("/api/v1/whatsapp/link")).andExpect(status().isOk());
        authed(post("/api/v1/ingest-token")).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("Con 2FA, vincular WhatsApp, crear el atajo y conectar Gmail piden el codigo")
    void withTwoFactor() throws Exception {
        enableTwoFactor();

        authed(post("/api/v1/whatsapp/link")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("vincular tu WhatsApp")));
        authed(post("/api/v1/ingest-token")).andExpect(status().isBadRequest());
        authed(post("/api/v1/gmail/connect")).andExpect(status().isBadRequest());
        withBody(post("/api/v1/whatsapp/link"), "{\"twoFactorCode\":\"000000\"}").andExpect(status().isUnauthorized());

        withBody(post("/api/v1/whatsapp/link"), "{\"twoFactorCode\":\"" + code(1) + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.code").exists());
        // El mismo codigo no sirve otra vez: el atajo pide uno nuevo (o uno de recuperacion).
        withBody(post("/api/v1/ingest-token"), "{\"twoFactorCode\":\"" + code(1) + "\"}").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Se listan junto a las sesiones, se quitan una por una, y cerrar las demas corta WhatsApp y el atajo pero no Gmail")
    void listAndClose() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("INSERT INTO whatsapp_links (user_id, phone, linked_at, created_at) VALUES (?, ?, ?, ?)", anaId, "+51999888777", now, now);
        authed(post("/api/v1/ingest-token")).andExpect(status().isCreated());
        jdbc.update("INSERT INTO gmail_connections (user_id, email, refresh_token, status, created_at) VALUES (?, ?, ?, ?, ?)",
                anaId, "ana@gmail.com", "cifrado", "ACTIVE", now);

        JsonNode list = JSON.readTree(authed(get("/api/v1/users/me/connections")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(list).hasSize(3);
        assertThat(list.get(0).get("kind").asString()).isEqualTo("WHATSAPP");
        assertThat(list.get(0).get("detail").asString()).isEqualTo("+51 9•• ••• 777");
        assertThat(list.get(1).get("kind").asString()).isEqualTo("SHORTCUT");
        assertThat(list.get(2).get("detail").asString()).isEqualTo("ana@gmail.com");

        authed(delete("/api/v1/users/me/connections/shortcut")).andExpect(status().isNoContent());
        authed(delete("/api/v1/users/me/connections/shortcut")).andExpect(status().isNotFound());
        authed(delete("/api/v1/users/me/connections/otra-cosa")).andExpect(status().isNotFound());

        authed(post("/api/v1/ingest-token")).andExpect(status().isCreated());
        authed(post("/api/v1/users/me/sessions/close-others")).andExpect(status().isOk())
                .andExpect(jsonPath("$.connections").value(2));
        JsonNode left = JSON.readTree(authed(get("/api/v1/users/me/connections")).andReturn().getResponse().getContentAsString());
        assertThat(left).hasSize(1);
        assertThat(left.get(0).get("kind").asString()).isEqualTo("GMAIL");
    }

    // ----------------------------------------------------------------------

    private void enableTwoFactor() throws Exception {
        jdbc.update("UPDATE users SET email_verified = TRUE WHERE id = ?", anaId);
        JsonNode setup = JSON.readTree(withBody(post("/api/v1/users/me/2fa/setup"), "{\"password\":\"" + PASSWORD + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        secret = Totp.fromBase32(setup.get("secret").asString());
        JsonNode enabled = JSON.readTree(withBody(post("/api/v1/users/me/2fa/enable"), "{\"code\":\"" + code(0) + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        token = "Bearer " + enabled.get("session").get("accessToken").asString();
    }

    private String code(int offset) {
        return Totp.code(secret, Totp.step(Instant.now()) + offset);
    }

    private ResultActions authed(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.header("Authorization", token));
    }

    private ResultActions withBody(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String body)
            throws Exception {
        return mockMvc.perform(request.header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body));
    }

}
