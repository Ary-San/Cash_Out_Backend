package com.checkout.backend.notification.push;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Notificaciones push: el aviso de la campanita sale al celular con la sesion abierta, y a ningun otro. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.push.enabled=true")
class PushApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();
    private static final String PHONE = "ExponentPushToken[abcdefghijklmnop123456]";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private ExpoPushClient expo;

    private String ana;

    @BeforeEach
    void setUp() throws Exception {
        when(expo.send(anyList())).thenReturn(List.of());
        ana = register("ana@utec.edu.pe");
        authed(ana, post("/api/v1/incomes"), "{\"amount\":500,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}").andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Un aviso de presupuesto llega al celular registrado, con su enlace")
    @SuppressWarnings("unchecked")
    void sendsTheBellToThePhone() throws Exception {
        authed(ana, post("/api/v1/users/me/push-tokens"), "{\"token\":\"" + PHONE + "\",\"platform\":\"android\"}").andExpect(status().isNoContent());
        authed(ana, post("/api/v1/users/me/push-tokens"), "{\"token\":\"no-es-un-token\",\"platform\":\"android\"}").andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/users/me/push-tokens"), "{\"token\":\"" + PHONE + "\",\"platform\":\"windows\"}").andExpect(status().isBadRequest());

        authed(ana, put("/api/v1/budgets/food"), "{\"amount\":50}").andExpect(status().isOk());
        authed(ana, post("/api/v1/expenses"), "{\"category\":\"FOOD\",\"amount\":45,\"date\":\"" + TODAY + "\",\"description\":\"Menú\"}")
                .andExpect(status().isCreated());

        ArgumentCaptor<List<ExpoPushClient.Message>> sent = ArgumentCaptor.forClass(List.class);
        verify(expo, timeout(3000)).send(sent.capture());
        ExpoPushClient.Message message = sent.getValue().get(0);
        assertThat(message.to()).isEqualTo(PHONE);
        assertThat(message.title()).isEqualTo("Vas en el 90 % de tu presupuesto de Comida");
        assertThat(message.data()).containsEntry("link", "/resumen");
    }

    @Test
    @DisplayName("Al cerrar la sesión de ese celular, o al quitar el token, ya no le llega nada")
    void closedSessionsGetNothing() throws Exception {
        authed(ana, post("/api/v1/users/me/push-tokens"), "{\"token\":\"" + PHONE + "\",\"platform\":\"ios\"}").andExpect(status().isNoContent());
        String session = jdbc.queryForObject("SELECT session_id FROM push_tokens", String.class);
        authed(ana, delete("/api/v1/users/me/sessions/" + session), null).andExpect(status().isNoContent());

        String again = login("ana@utec.edu.pe");
        authed(again, put("/api/v1/budgets/food"), "{\"amount\":50}").andExpect(status().isOk());
        authed(again, post("/api/v1/expenses"), "{\"category\":\"FOOD\",\"amount\":45,\"date\":\"" + TODAY + "\",\"description\":\"Menú\"}")
                .andExpect(status().isCreated());
        verify(expo, after(1500).never()).send(anyList());

        authed(again, post("/api/v1/users/me/push-tokens/remove"), "{\"token\":\"" + PHONE + "\"}").andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM push_tokens", Integer.class)).isZero();
    }

    // ----------------------------------------------------------------------

    private String register(String email) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    private String login(String email) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    private ResultActions authed(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        request.header("Authorization", token);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mockMvc.perform(request);
    }
}
