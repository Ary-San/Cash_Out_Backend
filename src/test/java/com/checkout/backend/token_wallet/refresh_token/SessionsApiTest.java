package com.checkout.backend.token_wallet.refresh_token;

import com.checkout.backend.email.EmailDetails;
import com.checkout.backend.email.EmailService;
import com.checkout.backend.security.RevokedSessions;
import com.checkout.backend.support.DatabaseCleaner;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Las sesiones activas: dispositivo y lugar, la sesion que sobrevive a la rotacion, cerrarlas y el aviso de inicio nuevo. */
@SpringBootTest
@AutoConfigureMockMvc
class SessionsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String WINDOWS = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/131.0 Safari/537.36";
    private static final String BODY = "{\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RevokedSessions revokedSessions;
    @MockitoBean private EmailService email;

    @BeforeEach
    void setUp() throws Exception {
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(null));
        mockMvc.perform(fromLaptop(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}")))
                .andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        revokedSessions.clear();
    }

    @Test
    @DisplayName("Cada sesion dice desde que dispositivo y lugar se abrio, y la actual va primero")
    void listsSessions() throws Exception {
        JsonNode laptop = login(fromLaptop(post("/api/v1/auth/login")));
        JsonNode phone = login(fromPhone(post("/api/v1/auth/login")));

        JsonNode sessions = list(phone.get("accessToken").asString());
        // El registro abrio una sesion y cada login otra: tres.
        assertThat(sessions).hasSize(3);
        assertThat(sessions.get(0).get("current").asBoolean()).isTrue();
        assertThat(sessions.get(0).get("device").asString()).isEqualTo("App Cash-Out en Android (Pixel 7)");
        assertThat(sessions.get(0).get("location").asString()).isEqualTo("San Juan de Lurigancho, Lima");
        assertThat(sessions.get(1).get("device").asString()).isEqualTo("Chrome en Windows");
        assertThat(sessions.get(1).get("location").asString()).isEqualTo("Miraflores, Lima");
        assertThat(sessions.get(1).get("ip").asString()).isEqualTo("127.0.•.•");
        assertThat(sessions.get(1).get("current").asBoolean()).isFalse();
        assertThat(laptop.get("accessToken").asString()).isNotBlank();
    }

    @Test
    @DisplayName("Renovar el token no crea otra sesion: es la misma, con su ultima actividad al dia")
    void rotationKeepsTheSession() throws Exception {
        JsonNode laptop = login(fromLaptop(post("/api/v1/auth/login")));
        String before = idOfCurrent(laptop.get("accessToken").asString());

        JsonNode renewed = JSON.readTree(mockMvc.perform(fromLaptop(post("/api/v1/auth/refresh")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + laptop.get("refreshToken").asString() + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());

        assertThat(idOfCurrent(renewed.get("accessToken").asString())).isEqualTo(before);
        assertThat(list(renewed.get("accessToken").asString())).hasSize(2);
    }

    @Test
    @DisplayName("Cerrar una sesion la saca en el acto: ni su token de acceso ni el de refresco sirven")
    void closingASessionKicksItOut() throws Exception {
        JsonNode laptop = login(fromLaptop(post("/api/v1/auth/login")));
        JsonNode phone = login(fromPhone(post("/api/v1/auth/login")));
        String phoneToken = phone.get("accessToken").asString();
        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + phoneToken)).andExpect(status().isOk());

        mockMvc.perform(delete("/api/v1/users/me/sessions/" + idOfCurrent(phoneToken))
                        .header("Authorization", "Bearer " + laptop.get("accessToken").asString()))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/users/me").header("Authorization", "Bearer " + phoneToken)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + phone.get("refreshToken").asString() + "\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/users/me/sessions/no-existe")
                        .header("Authorization", "Bearer " + laptop.get("accessToken").asString()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Cerrar todas las demas deja solo la actual")
    void closeOthers() throws Exception {
        login(fromPhone(post("/api/v1/auth/login")));
        JsonNode laptop = login(fromLaptop(post("/api/v1/auth/login")));
        String token = laptop.get("accessToken").asString();

        mockMvc.perform(post("/api/v1/users/me/sessions/close-others").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.closed").value(2));
        JsonNode left = list(token);
        assertThat(left).hasSize(1);
        assertThat(left.get(0).get("current").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("Entrar desde un dispositivo o lugar nuevo avisa por correo; desde uno conocido, no")
    void alertsOnUnfamiliarSignIn() throws Exception {
        reset(email);
        when(email.send(any())).thenReturn(CompletableFuture.completedFuture(null));

        login(fromLaptop(post("/api/v1/auth/login")));
        verify(email, never()).send(any());

        login(fromPhone(post("/api/v1/auth/login")));
        ArgumentCaptor<EmailDetails> sent = ArgumentCaptor.forClass(EmailDetails.class);
        verify(email, times(1)).send(sent.capture());
        assertThat(sent.getValue().subject()).isEqualTo("Nuevo inicio de sesión en Cash-Out");
        assertThat(sent.getValue().body()).contains("App Cash-Out en Android (Pixel 7)").contains("San Juan de Lurigancho, Lima");

        // La segunda vez desde ese celular ya es conocido.
        login(fromPhone(post("/api/v1/auth/login")));
        verify(email, times(1)).send(any());
    }

    // ----------------------------------------------------------------------

    private static MockHttpServletRequestBuilder fromLaptop(MockHttpServletRequestBuilder request) {
        return request.header("User-Agent", WINDOWS).header("x-vercel-ip-city", "Miraflores")
                .header("x-vercel-ip-country-region", "LIM").header("x-vercel-ip-country", "PE");
    }

    private static MockHttpServletRequestBuilder fromPhone(MockHttpServletRequestBuilder request) {
        return request.header("User-Agent", "okhttp/4.12.0").header("X-Cashout-Client", "android; Pixel 7")
                .header("x-vercel-ip-city", "San%20Juan%20de%20Lurigancho")
                .header("x-vercel-ip-country-region", "LMA").header("x-vercel-ip-country", "PE");
    }

    private JsonNode login(MockHttpServletRequestBuilder request) throws Exception {
        return JSON.readTree(mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private JsonNode list(String accessToken) throws Exception {
        return JSON.readTree(mockMvc.perform(get("/api/v1/users/me/sessions").header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String idOfCurrent(String accessToken) throws Exception {
        for (JsonNode session : list(accessToken)) {
            if (session.get("current").asBoolean()) {
                return session.get("id").asString();
            }
        }
        throw new AssertionError("Sin sesion actual");
    }

}
