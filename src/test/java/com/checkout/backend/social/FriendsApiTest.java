package com.checkout.backend.social;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.TreeSet;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 4A: amigos por codigo, privacidad de la tarjeta, insignias y ranking semanal. */
@SpringBootTest
@AutoConfigureMockMvc
class FriendsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TODAY = LocalDate.now(ZoneId.of("America/Lima")).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String ana;
    private String beto;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe", "Ana Torres");
        beto = register("beto@utec.edu.pe", "Beto Ruiz");
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Se agregan por código: solicitud, aviso, aceptar, y los errores comunes")
    void requestAndAccept() throws Exception {
        String code = code(ana);
        assertThat(code).matches("[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{8}");
        assertThat(code(ana)).isEqualTo(code);

        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code.toLowerCase().substring(0, 4) + " " + code.substring(4) + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.outgoing[0].name").value("Ana Torres"));
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code + "\"}").andExpect(status().isConflict());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code(beto) + "\"}").andExpect(status().isBadRequest());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"ZZZZZZZZ\"}").andExpect(status().isNotFound());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"hola\"}").andExpect(status().isBadRequest());

        JsonNode list = body(authed(ana, get("/api/v1/friends"), null));
        assertThat(list.get("incoming").get(0).get("name").asString()).isEqualTo("Beto Ruiz");
        assertThat(unreadTitles(ana)).contains("Solicitud de amistad");
        long request = list.get("incoming").get(0).get("id").asLong();
        // Beto no puede aceptar su propia solicitud.
        authed(beto, post("/api/v1/friends/requests/" + request + "/accept"), null).andExpect(status().isNotFound());

        authed(ana, post("/api/v1/friends/requests/" + request + "/accept"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.friends[0].name").value("Beto Ruiz")).andExpect(jsonPath("$.incoming.length()").value(0));
        authed(beto, get("/api/v1/friends"), null).andExpect(jsonPath("$.friends[0].name").value("Ana Torres"));
        assertThat(unreadTitles(beto)).contains("Ahora son amigos");
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code + "\"}").andExpect(status().isConflict());

        // Al mirar su tarjeta gana "En compañía" y le avisa.
        authed(ana, get("/api/v1/friends/me"), null).andExpect(jsonPath("$.card.badges[0].key").value("FIRST_FRIEND"));
        assertThat(unreadTitles(ana)).contains("Ganaste la insignia «En compañía»");
    }

    @Test
    @DisplayName("Si los dos se mandan solicitud, quedan como amigos; rechazar deja volver a intentarlo")
    void mutualAndReject() throws Exception {
        authed(ana, post("/api/v1/friends/requests"), "{\"code\":\"" + code(beto) + "\"}").andExpect(status().isOk());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code(ana) + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.friends.length()").value(1));

        String carla = register("carla@utec.edu.pe", "Carla");
        authed(carla, post("/api/v1/friends/requests"), "{\"code\":\"" + code(ana) + "\"}").andExpect(status().isOk());
        long request = body(authed(ana, get("/api/v1/friends"), null)).get("incoming").get(0).get("id").asLong();
        authed(ana, post("/api/v1/friends/requests/" + request + "/reject"), null).andExpect(jsonPath("$.incoming.length()").value(0));
        authed(carla, post("/api/v1/friends/requests"), "{\"code\":\"" + code(ana) + "\"}").andExpect(status().isOk());
    }

    @Test
    @DisplayName("La tarjeta muestra fichas ganadas, racha e insignias, nunca el saldo; se puede esconder")
    void cardPrivacy() throws Exception {
        befriend();
        authed(ana, post("/api/v1/incomes"), "{\"amount\":800,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}").andExpect(status().isCreated());
        authed(ana, post("/api/v1/expenses"), "{\"category\":\"FOOD\",\"amount\":25,\"date\":\"" + TODAY + "\",\"description\":\"Menú\"}")
                .andExpect(status().isCreated());
        long anaId = userId("ana@utec.edu.pe");

        String card = authed(beto, get("/api/v1/friends/" + anaId + "/card"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.hidden").value(false))
                .andExpect(jsonPath("$.streak").value(1))
                .andExpect(jsonPath("$.badges[*].key", org.hamcrest.Matchers.hasItem("FIRST_MOVEMENT")))
                .andReturn().getResponse().getContentAsString();
        JsonNode node = JSON.readTree(card);
        assertThat(node.get("totalEarned").decimalValue()).isPositive();
        assertThat(node.get("sources").get("MOVEMENTS").decimalValue()).isEqualByComparingTo(node.get("totalEarned").decimalValue());
        // Ni el saldo, ni montos de movimientos, ni el correo.
        assertThat(card).doesNotContain("800").doesNotContain("Menú").doesNotContain("ana@utec.edu.pe").doesNotContain("balance");

        authed(ana, put("/api/v1/friends/me/visibility"), "{\"visible\":false}").andExpect(jsonPath("$.visible").value(false));
        authed(beto, get("/api/v1/friends/" + anaId + "/card"), null).andExpect(jsonPath("$.hidden").value(true))
                .andExpect(jsonPath("$.totalEarned").doesNotExist()).andExpect(jsonPath("$.badges.length()").value(0));

        String carla = register("carla@utec.edu.pe", "Carla");
        authed(carla, get("/api/v1/friends/" + anaId + "/card"), null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Bloquear corta la amistad y no deja volver a mandar solicitud, sin revelar el bloqueo")
    void block() throws Exception {
        befriend();
        long anaId = userId("ana@utec.edu.pe");
        long betoId = userId("beto@utec.edu.pe");
        authed(beto, post("/api/v1/friends/" + anaId + "/block"), null).andExpect(jsonPath("$.friends.length()").value(0));
        authed(ana, get("/api/v1/friends"), null).andExpect(jsonPath("$.friends.length()").value(0));
        authed(ana, post("/api/v1/friends/requests"), "{\"code\":\"" + code(beto) + "\"}").andExpect(status().isNotFound());
        authed(ana, get("/api/v1/friends/" + betoId + "/card"), null).andExpect(status().isNotFound());
        // Ana no puede deshacer el bloqueo de Beto.
        authed(ana, delete("/api/v1/friends/" + betoId), null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("El ranking semanal ordena por fichas ganadas jugando, conmigo incluido")
    void weeklyRanking() throws Exception {
        befriend();
        String carla = register("carla@utec.edu.pe", "Carla");
        play("beto@utec.edu.pe", "MINIGAME", 30);
        play("beto@utec.edu.pe", "ROOM_PRIZE", 20);
        play("ana@utec.edu.pe", "MINIGAME", 15);
        play("ana@utec.edu.pe", "MOVEMENT", 99);
        play("carla@utec.edu.pe", "MINIGAME", 500);

        authed(ana, get("/api/v1/friends/ranking"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows.length()").value(2))
                .andExpect(jsonPath("$.rows[0].name").value("Beto Ruiz"))
                .andExpect(jsonPath("$.rows[0].tokens").value(50))
                .andExpect(jsonPath("$.rows[1].me").value(true))
                .andExpect(jsonPath("$.rows[1].tokens").value(15));
        assertThat(carla).isNotBlank();
    }

    @Test
    @DisplayName("La racha cuenta hasta hoy o hasta ayer, y la mejor racha es la más larga")
    void streaks() {
        LocalDate today = LocalDate.of(2026, 11, 28);
        TreeSet<LocalDate> days = new TreeSet<>();
        for (int i = 1; i <= 3; i++) days.add(today.minusDays(i));
        for (int i = 10; i <= 16; i++) days.add(today.minusDays(i));
        assertThat(SocialStats.currentStreak(days, today)).isEqualTo(3);
        assertThat(SocialStats.bestStreak(days)).isEqualTo(7);
        days.remove(today.minusDays(1));
        assertThat(SocialStats.currentStreak(days, today)).isZero();
    }

    // ----------------------------------------------------------------------

    private void befriend() throws Exception {
        authed(ana, post("/api/v1/friends/requests"), "{\"code\":\"" + code(beto) + "\"}").andExpect(status().isOk());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code(ana) + "\"}").andExpect(jsonPath("$.friends.length()").value(1));
    }

    private void play(String email, String reason, int amount) {
        Long wallet = jdbc.queryForObject("SELECT w.id FROM token_wallets w JOIN users u ON u.id = w.user_id WHERE u.email = ?", Long.class, email);
        jdbc.update("INSERT INTO token_transactions (amount, balance_after, created_at, reason, token_wallet_id) VALUES (?, ?, ?, ?, ?)",
                amount, amount, LocalDateTime.now(), reason, wallet);
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    private String code(String token) throws Exception {
        return body(authed(token, get("/api/v1/friends/me"), null)).get("code").asString();
    }

    private java.util.List<String> unreadTitles(String token) throws Exception {
        java.util.List<String> titles = new java.util.ArrayList<>();
        body(authed(token, get("/api/v1/notifications"), null)).get("content").forEach(n -> titles.add(n.get("title").asString()));
        return titles;
    }

    private JsonNode body(ResultActions result) throws Exception {
        return JSON.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String register(String email, String name) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"))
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
