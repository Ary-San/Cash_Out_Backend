package com.checkout.backend.social;

import com.checkout.backend.support.DatabaseCleaner;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 4B: desafios de ¿Sube o baja?, retos de ahorro, cuentas compartidas con amigos e invitaciones a salas. */
@SpringBootTest
@AutoConfigureMockMvc
class FriendsChallengesApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final LocalDate TODAY = LocalDate.now(ZoneId.of("America/Lima"));

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;

    private String ana;
    private String beto;
    private long anaId;
    private long betoId;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe", "Ana Torres");
        beto = register("beto@utec.edu.pe", "Beto Ruiz");
        anaId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'ana@utec.edu.pe'", Long.class);
        betoId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'beto@utec.edu.pe'", Long.class);
        authed(ana, post("/api/v1/friends/requests"), "{\"code\":\"" + code(beto) + "\"}").andExpect(status().isOk());
        authed(beto, post("/api/v1/friends/requests"), "{\"code\":\"" + code(ana) + "\"}").andExpect(jsonPath("$.friends.length()").value(1));
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Desafío: los dos juegan los mismos 5 casos, el resultado se ve al final y se avisa a los dos")
    void updownChallenge() throws Exception {
        // 6 casos con su resultado: subidas de 10 %, bajadas de -10 %.
        for (int i = 0; i < 6; i++) {
            jdbc.update("INSERT INTO updown_cases (symbol, cutoff, sector, name, context, lesson, change_percent, active, times_played, created_at) "
                    + "VALUES (?, ?, 'Tecnología', ?, 'Contexto', 'Lección', ?, TRUE, 0, ?)",
                    "SYM" + i, TODAY.minusYears(1).minusDays(i), "Caso " + i, i % 2 == 0 ? 10 : -10, LocalDateTime.now());
        }
        JsonNode created = body(authed(ana, post("/api/v1/challenges"), "{\"friendId\":" + betoId + "}"), 201);
        long id = created.get("id").asLong();
        assertThat(created.get("cases")).hasSize(5);
        assertThat(created.get("cases").get(0).get("outcome").isNull()).isTrue();
        assertThat(titles(beto)).contains("Te desafiaron a ¿Sube o baja?");

        List<String> right = new ArrayList<>();
        created.get("cases").forEach(c -> right.add(jdbc.queryForObject("SELECT change_percent FROM updown_cases WHERE id = ?",
                Double.class, c.get("id").asLong()) > 0 ? "UP" : "DOWN"));
        String perfect = JSON.writeValueAsString(right);
        List<String> wrong = right.stream().map(a -> a.equals("UP") ? "DOWN" : "UP").toList();
        wrong = new ArrayList<>(wrong);
        wrong.set(0, right.get(0));

        authed(ana, post("/api/v1/challenges/" + id + "/answers"), "{\"answers\":[\"UP\"]}").andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/challenges/" + id + "/answers"), "{\"answers\":" + perfect + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.myScore").value(5)).andExpect(jsonPath("$.theirScore").doesNotExist())
                .andExpect(jsonPath("$.myTurn").value(false)).andExpect(jsonPath("$.cases[0].outcome").exists());
        authed(ana, post("/api/v1/challenges/" + id + "/answers"), "{\"answers\":" + perfect + "}").andExpect(status().isConflict());
        // Beto todavía no ve el resultado de cada caso.
        authed(beto, get("/api/v1/challenges/" + id), null).andExpect(jsonPath("$.myTurn").value(true))
                .andExpect(jsonPath("$.cases[0].outcome").doesNotExist());

        authed(beto, post("/api/v1/challenges/" + id + "/answers"), "{\"answers\":" + JSON.writeValueAsString(wrong) + "}")
                .andExpect(jsonPath("$.status").value("DONE")).andExpect(jsonPath("$.result").value("LOST"))
                .andExpect(jsonPath("$.myScore").value(1)).andExpect(jsonPath("$.theirScore").value(5));
        authed(ana, get("/api/v1/challenges"), null).andExpect(jsonPath("$[0].result").value("WON"));
        assertThat(titles(ana)).contains("Resultado del desafío con Beto Ruiz");

        String carla = register("carla@utec.edu.pe", "Carla");
        authed(carla, post("/api/v1/challenges"), "{\"friendId\":" + anaId + "}").andExpect(status().isNotFound());
        authed(carla, get("/api/v1/challenges/" + id), null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Reto de ahorro: cada uno ve su monto y de los demás solo el %, y al cumplirlo gana fichas una vez")
    void savingsChallenge() throws Exception {
        JsonNode created = body(authed(ana, post("/api/v1/savings-challenges"), "{\"title\":\"S/ 200 en el mes\",\"target\":200,\"startsOn\":\""
                + TODAY + "\",\"endsOn\":\"" + TODAY.plusDays(20) + "\",\"friendIds\":[" + betoId + "]}"), 201);
        long id = created.get("id").asLong();
        assertThat(titles(beto)).contains("Te invitaron a un reto de ahorro");
        authed(beto, get("/api/v1/savings-challenges"), null).andExpect(jsonPath("$[0].myStatus").value("INVITED"));
        authed(beto, post("/api/v1/savings-challenges/" + id + "/respond"), "{\"accept\":true}").andExpect(jsonPath("$.myStatus").value("ACCEPTED"));

        authed(ana, post("/api/v1/incomes"), "{\"amount\":300,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}").andExpect(status().isCreated());
        authed(ana, post("/api/v1/expenses"), "{\"category\":\"FOOD\",\"amount\":60,\"date\":\"" + TODAY + "\",\"description\":\"Menú\"}")
                .andExpect(status().isCreated());
        authed(ana, get("/api/v1/savings-challenges"), null)
                .andExpect(jsonPath("$[0].members[0].name").value("Ana Torres"))
                .andExpect(jsonPath("$[0].members[0].saved").value(240))
                .andExpect(jsonPath("$[0].members[0].percent").value(120))
                .andExpect(jsonPath("$[0].members[0].completed").value(true));
        authed(ana, get("/api/v1/savings-challenges"), null).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM token_transactions WHERE reason = 'SAVINGS_CHALLENGE'", Integer.class)).isEqualTo(1);
        // Beto ve el % de Ana, no su monto.
        authed(beto, get("/api/v1/savings-challenges"), null)
                .andExpect(jsonPath("$[0].members[0].percent").value(120))
                .andExpect(jsonPath("$[0].members[0].saved").doesNotExist());
        assertThat(titles(beto)).contains("Ana Torres cumplió el reto");

        authed(ana, post("/api/v1/savings-challenges"), "{\"title\":\"X\",\"target\":5,\"endsOn\":\"" + TODAY.plusDays(20) + "\",\"friendIds\":[" + betoId + "]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/savings-challenges"), "{\"title\":\"X\",\"target\":50,\"endsOn\":\"" + TODAY.plusDays(2) + "\",\"friendIds\":[" + betoId + "]}")
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Cuenta compartida con un amigo: la ve en su app, avisa que pagó (una vez al día) y le llega la confirmación")
    void splitWithFriend() throws Exception {
        authed(ana, post("/api/v1/incomes"), "{\"amount\":500,\"source\":\"Sueldo\",\"date\":\"" + TODAY + "\"}").andExpect(status().isCreated());
        JsonNode bill = body(authed(ana, post("/api/v1/split-bills"), "{\"title\":\"Cena\",\"category\":\"FOOD\",\"total\":60,"
                + "\"people\":[{\"friendUserId\":" + betoId + "}]}"), 201);
        assertThat(bill.get("parts").get(0).get("name").asString()).isEqualTo("Beto Ruiz");
        assertThat(bill.get("parts").get(0).get("friend").asBoolean()).isTrue();
        assertThat(titles(beto)).contains("Ana Torres dividió «Cena» contigo");

        JsonNode owed = body(authed(beto, get("/api/v1/split-bills/owed"), null), 200);
        assertThat(owed.get(0).get("kind").asString()).isEqualTo("I_OWE");
        assertThat(owed.get(0).get("amount").decimalValue()).isEqualByComparingTo("30");
        assertThat(owed.get(0).get("ownerName").asString()).isEqualTo("Ana Torres");
        long part = owed.get(0).get("partId").asLong();

        authed(beto, post("/api/v1/split-bills/owed/" + part + "/nudge"), null).andExpect(jsonPath("$.canNudge").value(false));
        authed(beto, post("/api/v1/split-bills/owed/" + part + "/nudge"), null).andExpect(status().isBadRequest());
        assertThat(titles(ana)).contains("Beto Ruiz dice que ya te pagó");

        authed(ana, post("/api/v1/split-bills/" + bill.get("id").asLong() + "/parts/" + part + "/paid"), null).andExpect(status().isOk());
        authed(beto, get("/api/v1/split-bills/owed"), null).andExpect(jsonPath("$[0].settled").value(true));
        assertThat(titles(beto)).contains("Ana Torres confirmó tu pago");

        String carla = register("carla@utec.edu.pe", "Carla");
        long carlaId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'carla@utec.edu.pe'", Long.class);
        authed(ana, post("/api/v1/split-bills"), "{\"title\":\"X\",\"total\":20,\"people\":[{\"friendUserId\":" + carlaId + "}]}")
                .andExpect(status().isNotFound());
        authed(carla, post("/api/v1/split-bills/owed/" + part + "/nudge"), null).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Invitar a una sala valida el código, que la sala exista y que sean amigos")
    void roomInvites() throws Exception {
        authed(ana, post("/api/v1/friends/room-invites"), "{\"game\":\"RACE\",\"code\":\"12\",\"friendIds\":[" + betoId + "]}")
                .andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/friends/room-invites"), "{\"game\":\"UPDOWN\",\"code\":\"ZZZZ99\",\"friendIds\":[" + betoId + "]}")
                .andExpect(status().isNotFound());
        authed(ana, post("/api/v1/friends/room-invites"), "{\"game\":\"RACE\",\"code\":\"ZZZZ99\",\"friendIds\":[]}")
                .andExpect(status().isBadRequest());
    }

    // ----------------------------------------------------------------------

    private String code(String token) throws Exception {
        return body(authed(token, get("/api/v1/friends/me"), null), 200).get("code").asString();
    }

    private List<String> titles(String token) throws Exception {
        List<String> titles = new ArrayList<>();
        body(authed(token, get("/api/v1/notifications"), null), 200).get("content").forEach(n -> titles.add(n.get("title").asString()));
        return titles;
    }

    private JsonNode body(ResultActions result, int status) throws Exception {
        return JSON.readTree(result.andExpect(status().is(status)).andReturn().getResponse().getContentAsString());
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
