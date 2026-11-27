package com.checkout.backend.user.twofactor;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** La verificacion en dos pasos de punta a punta: activar, entrar, recuperar, reautenticar y apagar. */
@SpringBootTest
@AutoConfigureMockMvc
class TwoFactorApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "Secreto123!";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TwoFactorChallenges challenges;

    private String token;
    private String refresh;
    private byte[] secret;

    @BeforeEach
    void setUp() throws Exception {
        JsonNode ana = JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        token = "Bearer " + ana.get("accessToken").asString();
        refresh = ana.get("refreshToken").asString();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        challenges.clear();
    }

    @Test
    @DisplayName("Activar pide correo confirmado y la contrasena, y recien se activa con el primer codigo")
    void enabling() throws Exception {
        proof("/setup", "{\"password\":\"" + PASSWORD + "\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Confirma tu correo")));
        verifyEmail();
        proof("/setup", "{\"password\":\"Otra123!\"}").andExpect(status().isUnauthorized());

        JsonNode setup = JSON.readTree(proof("/setup", "{\"password\":\"" + PASSWORD + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(setup.get("otpauthUri").asString()).startsWith("otpauth://totp/Cash-Out%3Aana%40utec.edu.pe?secret=")
                .contains("&issuer=Cash-Out");
        secret = Totp.fromBase32(setup.get("secret").asString());
        // A medio camino todavia no pide nada al entrar.
        status2fa().andExpect(jsonPath("$.pending").value(true)).andExpect(jsonPath("$.enabled").value(false));
        login().andExpect(jsonPath("$.accessToken").exists());

        proof("/enable", "{\"code\":\"000000\"}").andExpect(status().isUnauthorized());
        JsonNode enabled = JSON.readTree(proof("/enable", "{\"code\":\"" + code(0) + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(enabled.get("recoveryCodes")).hasSize(10);
        assertThat(enabled.get("recoveryCodes").get(0).asString()).matches("[2-9A-Z]{5}-[2-9A-Z]{5}");
        assertThat(enabled.get("session").get("user").get("twoFactorEnabled").asBoolean()).isTrue();
        // Las demas sesiones se cerraron: el refresh token de antes ya no sirve.
        mockMvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refresh + "\"}")).andExpect(status().isUnauthorized());
        token = "Bearer " + enabled.get("session").get("accessToken").asString();
        status2fa().andExpect(jsonPath("$.enabled").value(true)).andExpect(jsonPath("$.recoveryCodesLeft").value(10));
    }

    @Test
    @DisplayName("Con 2FA, la contrasena sola no entrega tokens: el desafio mas el codigo si, una sola vez")
    void loginChallenge() throws Exception {
        List<String> recovery = enable();

        JsonNode first = JSON.readTree(login().andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(first.has("accessToken")).isFalse();
        assertThat(first.get("twoFactorRequired").asBoolean()).isTrue();
        String challenge = first.get("twoFactorChallenge").asString();

        verify(challenge, "123456").andExpect(status().isUnauthorized());
        verify(challenge, code(1)).andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").exists());
        // El desafio se gasto, y el mismo codigo no sirve de nuevo ni con un desafio nuevo.
        verify(challenge, code(1)).andExpect(status().isUnauthorized());
        verify(newChallenge(), code(1)).andExpect(status().isUnauthorized());

        // Un codigo de recuperacion sirve, una vez, escrito como sea.
        String spare = recovery.get(3);
        verify(newChallenge(), " " + spare.toLowerCase() + " ").andExpect(status().isOk());
        verify(newChallenge(), spare).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Al quinto codigo incorrecto el desafio muere y hay que volver a poner la contrasena")
    void challengeAttempts() throws Exception {
        enable();
        String challenge = newChallenge();
        for (int attempt = 0; attempt < TwoFactorChallenges.MAX_ATTEMPTS; attempt++) {
            verify(challenge, "000000").andExpect(status().isUnauthorized());
        }
        verify(challenge, code(1)).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("venció")));
    }

    @Test
    @DisplayName("Eliminar la cuenta y cambiar la contrasena tambien piden el codigo; apagar 2FA pide contrasena y codigo")
    void reauthentication() throws Exception {
        List<String> recovery = enable();

        mockMvc.perform(put("/api/v1/users/me/password").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"Nueva2026!\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(delete("/api/v1/users/me").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isBadRequest());

        proof("/disable", "{\"password\":\"" + PASSWORD + "\"}").andExpect(status().isBadRequest());
        proof("/disable", "{\"password\":\"Otra123!\",\"code\":\"" + recovery.get(0) + "\"}").andExpect(status().isUnauthorized());
        proof("/disable", "{\"password\":\"" + PASSWORD + "\",\"code\":\"" + recovery.get(1) + "\"}").andExpect(status().isNoContent());
        status2fa().andExpect(jsonPath("$.enabled").value(false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM totp_recovery_codes", Integer.class)).isZero();
        login().andExpect(jsonPath("$.accessToken").exists());
    }

    @Test
    @DisplayName("Los codigos de recuperacion se renuevan con un codigo de la app, y los viejos dejan de servir")
    void regenerate() throws Exception {
        List<String> old = enable();
        proof("/recovery-codes", "{\"code\":\"" + old.get(0) + "\"}").andExpect(status().isOk());
        JsonNode fresh = JSON.readTree(proof("/recovery-codes", "{\"code\":\"" + code(1) + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(fresh.get("recoveryCodes")).hasSize(10);
        verify(newChallenge(), old.get(5)).andExpect(status().isUnauthorized());
        verify(newChallenge(), fresh.get("recoveryCodes").get(0).asString()).andExpect(status().isOk());
    }

    // ----------------------------------------------------------------------

    private List<String> enable() throws Exception {
        verifyEmail();
        JsonNode setup = JSON.readTree(proof("/setup", "{\"password\":\"" + PASSWORD + "\"}")
                .andReturn().getResponse().getContentAsString());
        secret = Totp.fromBase32(setup.get("secret").asString());
        JsonNode enabled = JSON.readTree(proof("/enable", "{\"code\":\"" + code(0) + "\"}")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        token = "Bearer " + enabled.get("session").get("accessToken").asString();
        List<String> codes = new ArrayList<>();
        enabled.get("recoveryCodes").forEach(node -> codes.add(node.asString()));
        return codes;
    }

    /** El codigo de la app, 'offset' pasos de 30 s despues de ahora (la ventana acepta uno). */
    private String code(int offset) {
        return Totp.code(secret, Totp.step(Instant.now()) + offset);
    }

    private void verifyEmail() {
        jdbc.update("UPDATE users SET email_verified = TRUE WHERE email = ?", "ana@utec.edu.pe");
    }

    private ResultActions login() throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"ana@utec.edu.pe\",\"password\":\"" + PASSWORD + "\"}"));
    }

    private String newChallenge() throws Exception {
        return JSON.readTree(login().andReturn().getResponse().getContentAsString()).get("twoFactorChallenge").asString();
    }

    private ResultActions verify(String challenge, String code) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/2fa/verify").contentType(MediaType.APPLICATION_JSON)
                .content("{\"challenge\":\"" + challenge + "\",\"code\":\"" + code + "\"}"));
    }

    private ResultActions proof(String path, String body) throws Exception {
        return mockMvc.perform(post("/api/v1/users/me/2fa" + path).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions status2fa() throws Exception {
        return mockMvc.perform(get("/api/v1/users/me/2fa").header("Authorization", token));
    }

}
