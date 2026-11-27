package com.checkout.backend.assistant;

import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.classifier.ClassificationInput;
import com.checkout.backend.assistant.classifier.UserRuleClassifier;
import com.checkout.backend.assistant.parser.LlmMovementParser;
import com.checkout.backend.assistant.parser.LlmMovementParser.Reading;
import com.checkout.backend.assistant.parser.ParsedMovement;
import com.checkout.backend.assistant.parser.ParsedMovement.Currency;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.support.DatabaseCleaner;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Las tarjetas cuando la frase la lee Claude, con Claude simulado: no gasta creditos. */
@SpringBootTest
@AutoConfigureMockMvc
class LlmDraftsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserRuleClassifier rules;
    @MockitoBean private LlmMovementParser llm;

    private String token;
    private long userId;

    @BeforeEach
    void setUp() throws Exception {
        JsonNode auth = JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString());
        token = "Bearer " + auth.get("accessToken").asString();
        userId = auth.get("user").get("id").asLong();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
    }

    @Test
    @DisplayName("Lo que lee Claude llega a la tarjeta con su categoria y marcado como CLAUDE")
    void claudeReadsTheMessage() throws Exception {
        when(llm.parse(anyLong(), anyString(), any())).thenReturn(Optional.of(List.of(
                reading("Almuerzo en el Tambo", "15.00", Kind.EXPENSE, ExpenseCategory.FOOD))));

        drafts("{\"text\":\"almuerzo en el tambo 15 lucas\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.drafts.length()").value(1))
                .andExpect(jsonPath("$.drafts[0].description").value("Almuerzo en el Tambo"))
                .andExpect(jsonPath("$.drafts[0].amount").value(15.00))
                .andExpect(jsonPath("$.drafts[0].category").value("FOOD"))
                .andExpect(jsonPath("$.drafts[0].source").value("CLAUDE"));
    }

    @Test
    @DisplayName("Una regla que es exactamente la descripcion gana a lo que sugiera Claude")
    void exactUserRulesWin() throws Exception {
        rules.learn(new ClassificationInput(userId, "Almuerzo en el Tambo", null, null, null), Kind.EXPENSE,
                ExpenseCategory.LEISURE);
        when(llm.parse(anyLong(), anyString(), any())).thenReturn(Optional.of(List.of(
                reading("Almuerzo en el Tambo", "15.00", Kind.EXPENSE, ExpenseCategory.FOOD))));

        drafts("{\"text\":\"almuerzo en el tambo 15\"}")
                .andExpect(jsonPath("$.drafts[0].category").value("LEISURE"))
                .andExpect(jsonPath("$.drafts[0].source").value("USER_RULE"));
    }

    @Test
    @DisplayName("Una regla parcial no decide sola: va a Claude como preferencia y gana lo que el lee")
    void partialRulesAreOnlyHints() throws Exception {
        rules.learn(new ClassificationInput(userId, "Uber", null, null, null), Kind.EXPENSE, ExpenseCategory.TRANSPORT);
        when(llm.parse(anyLong(), anyString(), any())).thenReturn(Optional.of(List.of(
                reading("Uber Eats pizza", "30.00", Kind.EXPENSE, ExpenseCategory.FOOD))));

        drafts("{\"text\":\"uber eats pizza 30\"}")
                .andExpect(jsonPath("$.drafts[0].category").value("FOOD"))
                .andExpect(jsonPath("$.drafts[0].source").value("CLAUDE"));
        verify(llm).parse(anyLong(), anyString(), argThat(preferences -> preferences.size() == 1
                && preferences.get(0).getPattern().equals("uber")));
    }

    @Test
    @DisplayName("Si Claude no puede leerla, la frase la lee el parser de reglas como siempre")
    void fallsBackToRules() throws Exception {
        when(llm.parse(anyLong(), anyString(), any())).thenReturn(Optional.empty());

        drafts("{\"text\":\"taxi 12\"}")
                .andExpect(jsonPath("$.drafts[0].description").value("Taxi"))
                .andExpect(jsonPath("$.drafts[0].category").value("TRANSPORT"))
                .andExpect(jsonPath("$.drafts[0].source").value("KEYWORDS"));
    }

    private static Reading reading(String description, String amount, Kind kind, ExpenseCategory category) {
        ParsedMovement movement = new ParsedMovement(description, new BigDecimal(amount), Currency.PEN, LocalDate.now(), null,
                kind == Kind.INCOME ? ParsedMovement.Hint.INCOME : ParsedMovement.Hint.EXPENSE, List.of());
        return new Reading(movement, kind, category, 0.9);
    }

    private ResultActions drafts(String body) throws Exception {
        return mockMvc.perform(post("/api/v1/assistant/drafts").header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

}
