package com.checkout.backend.subscription.engine;

import com.anthropic.client.AnthropicClient;
import com.checkout.backend.support.DatabaseCleaner;
import com.checkout.backend.subscription.Subscription;
import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.SubscriptionRepository;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Mail;
import com.checkout.backend.user.model.Role;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import static com.checkout.backend.subscription.engine.SyntheticScenarios.d;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** El motor con la base: cache por correo, idempotencia, modo sombra, aplicar sin destruir y correcciones. Claude simulado. */
@SpringBootTest
@AutoConfigureMockMvc
@org.springframework.test.context.TestPropertySource(properties = "subscriptions.engine=shadow")
class SubscriptionEngineApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "Secreto123!";

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SubscriptionEngine engine;
    @Autowired private SubscriptionRepository subscriptions;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwordEncoder;
    @MockitoBean private SieClassifier classifier;

    private final AnthropicClient client = Mockito.mock(AnthropicClient.class);
    private final Map<String, SieReading.Item> readings = new HashMap<>();
    private String ana;
    private Long anaId;
    private List<MailText> mails;

    @BeforeEach
    void setUp() throws Exception {
        ana = register("ana@utec.edu.pe");
        anaId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'ana@utec.edu.pe'", Long.class);
        Mail spotify = SyntheticScenarios.renewal("Spotify", "Spotify <no-reply@spotify.com>", "Spotify Premium", "PEN", 20.90, Period.MONTHLY, d(10));
        Mail amazon = SyntheticScenarios.order("Amazon", "Amazon.com <auto-confirm@amazon.com>", "Audífonos", "USD", 45, d(8), 77);
        Mail oxxo = SyntheticScenarios.bank("OXXO INDEPENDENCIA", "Oxxo", 26.98, d(19), EmailClass.ONE_TIME_PURCHASE);
        mails = List.of(text("g-spotify", spotify), text("g-amazon", amazon), text("g-oxxo", oxxo));
        readings.put("g-spotify", spotify.ideal());
        readings.put("g-amazon", amazon.ideal());
        when(classifier.classify(any(), anyList())).thenAnswer(inv -> {
            List<MailText> asked = inv.getArgument(1);
            Map<String, SieReading.Item> out = new HashMap<>();
            asked.forEach(m -> {
                if (readings.containsKey(m.id())) out.put(m.id(), readings.get(m.id()));
            });
            return out;
        });
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    private static MailText text(String id, Mail m) {
        return new MailText(id, m.text().from(), m.text().subject(), m.text().date(), m.text().text());
    }

    @Test
    @DisplayName("Un correo ya leido no vuelve a Claude; repetir la busqueda no duplica nada")
    void cacheAndIdempotency() {
        SubscriptionEngine.Run first = engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE);
        engine.apply(anaId, first.decisions());
        assertThat(first.classified()).isEqualTo(2);
        assertThat(first.byRule()).isEqualTo(1);

        SubscriptionEngine.Run second = engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE);
        engine.apply(anaId, second.decisions());
        assertThat(second.fromCache()).isEqualTo(3);
        assertThat(second.classified()).isZero();
        verify(classifier, times(1)).classify(any(), anyList());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM subscription_email_readings WHERE user_id = ?", Integer.class, anaId)).isEqualTo(3);
        List<Subscription> saved = subscriptions.findByUserIdOrderByServiceAsc(anaId);
        assertThat(saved).hasSize(1);
        assertThat(saved.getFirst().getService()).isEqualTo("Spotify Premium");
        assertThat(saved.getFirst().getEngine()).isEqualTo(Subscription.Engine.SIE);
        assertThat(saved.getFirst().getConfidenceLevel()).isEqualTo(Subscription.Confidence.HIGH);
        assertThat(saved.getFirst().getEvidence()).contains("AUTO_RENEWAL");
        // Ni el correo ni su texto se guardan: solo la lectura.
        assertThat(jdbc.queryForList("SELECT reading FROM subscription_email_readings", String.class))
                .noneMatch(r -> r.contains("Puedes cancelar cuando quieras"));
    }

    @Test
    @DisplayName("Si Claude no responde, el correo no queda guardado y se vuelve a intentar en la proxima busqueda")
    void failedBatchRetries() {
        readings.clear();
        SubscriptionEngine.Run run = engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE);
        assertThat(run.unread()).isEqualTo(2);
        readings.put("g-spotify", SyntheticScenarios.renewal("Spotify", "Spotify <no-reply@spotify.com>", "Spotify Premium", "PEN", 20.90,
                Period.MONTHLY, d(10)).ideal());
        assertThat(engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE).classified()).isEqualTo(1);
    }

    @Test
    @DisplayName("Modo sombra: no toca las suscripciones y compara con el sistema anterior")
    void shadowMode() throws Exception {
        legacy("oxxo independencia", "OXXO INDEPENDENCIA");
        legacy("spotify", "Spotify");
        engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SHADOW);

        assertThat(subscriptions.findByUserIdOrderByServiceAsc(anaId)).hasSize(2)
                .allMatch(s -> s.getEngine() == Subscription.Engine.LEGACY && !s.isRequiresReview());
        authed(ana, get("/api/v1/subscriptions/engine/comparison"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("SHADOW"))
                .andExpect(jsonPath("$.agreed[0].service").value("Spotify"))
                .andExpect(jsonPath("$.onlyLegacy[0].service").value("OXXO INDEPENDENCIA"));
    }

    @Test
    @DisplayName("Al aplicar, lo del sistema anterior no se borra: queda por revisar; la misma relacion se reusa")
    void applyIsNonDestructive() {
        legacy("oxxo independencia", "OXXO INDEPENDENCIA");
        legacy("spotify", "Spotify");
        engine.apply(anaId, engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE).decisions());

        List<Subscription> saved = subscriptions.findByUserIdOrderByServiceAsc(anaId);
        assertThat(saved).hasSize(2);
        Subscription oxxo = saved.stream().filter(s -> s.getService().startsWith("OXXO")).findFirst().orElseThrow();
        assertThat(oxxo.isRequiresReview()).isTrue();
        assertThat(oxxo.isDismissed()).isFalse();
        Subscription spotify = saved.stream().filter(s -> s.getService().startsWith("Spotify")).findFirst().orElseThrow();
        assertThat(spotify.getEngine()).isEqualTo(Subscription.Engine.SIE);
    }

    @Test
    @DisplayName("Las correcciones se guardan con lo que habia decidido el motor y no se vuelven a sugerir")
    void feedback() throws Exception {
        engine.apply(anaId, engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE).decisions());
        Long id = subscriptions.findByUserIdOrderByServiceAsc(anaId).getFirst().getId();

        authed(ana, post("/api/v1/subscriptions/" + id + "/feedback"), "{\"verdict\":\"QUIZAS\"}").andExpect(status().isBadRequest());
        authed(ana, post("/api/v1/subscriptions/" + id + "/feedback"), "{\"verdict\":\"NOT_SURE\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.requiresReview").value(true));
        authed(ana, post("/api/v1/subscriptions/" + id + "/feedback"), "{\"verdict\":\"ONE_TIME\"}").andExpect(status().isNoContent());

        assertThat(jdbc.queryForList("SELECT previous_label FROM subscription_feedback ORDER BY id", String.class))
                .hasSize(2).allMatch(l -> l.startsWith("SIE "));
        assertThat(jdbc.queryForObject("SELECT message_ids FROM subscription_feedback WHERE verdict = 'ONE_TIME'", String.class)).contains("g-spotify");
        // Volver a buscar no la trae de vuelta.
        engine.apply(anaId, engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE).decisions());
        assertThat(subscriptions.findById(id).orElseThrow().isDismissed()).isTrue();
        assertThat(subscriptions.findByUserIdOrderByServiceAsc(anaId)).hasSize(1);
        authed(ana, get("/api/v1/subscriptions"), null).andExpect(status().isOk()).andExpect(jsonPath("$.subscriptions.length()").value(0));
    }

    @Test
    @DisplayName("Las metricas de correcciones son solo de administracion")
    void quality() throws Exception {
        users.save(User.builder().name("Alba").email("alba@utec.edu.pe").passwordHash(passwordEncoder.encode(PASSWORD))
                .roles(java.util.EnumSet.of(Role.ADMIN)).build());
        String admin = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"alba@utec.edu.pe\",\"password\":\"" + PASSWORD + "\"}")).andReturn().getResponse().getContentAsString())
                .get("accessToken").asString();
        engine.apply(anaId, engine.analyze(anaId, client, mails, SubscriptionDecision.Mode.SIE).decisions());
        Long id = subscriptions.findByUserIdOrderByServiceAsc(anaId).getFirst().getId();
        authed(ana, post("/api/v1/subscriptions/" + id + "/feedback"), "{\"verdict\":\"IS_SUBSCRIPTION\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.userConfirmed").value(true));

        authed(ana, get("/api/v1/subscriptions/engine/quality"), null).andExpect(status().isForbidden());
        authed(admin, get("/api/v1/subscriptions/engine/quality"), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.feedbackTotal").value(1))
                .andExpect(jsonPath("$.precisionSieHigh").value(1.0));
        verify(classifier, never()).classify(any(), Mockito.argThat(List::isEmpty));
    }

    // ------------------------------------------------------------------

    private void legacy(String key, String service) {
        jdbc.update("INSERT INTO subscriptions (user_id, service_key, service, currency, period, status, evidence_count, source, dismissed, updated_at) "
                + "VALUES (?, ?, ?, 'PEN', 'UNKNOWN', 'ACTIVE', 1, 'EMAIL', FALSE, CURRENT_TIMESTAMP)", anaId, key, service);
    }

    private String register(String email) throws Exception {
        return "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    private ResultActions authed(String token, MockHttpServletRequestBuilder request, String body) throws Exception {
        request.header("Authorization", token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        return mockMvc.perform(request);
    }
}
