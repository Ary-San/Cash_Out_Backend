package com.checkout.backend.assistant;

import com.checkout.backend.ai.AiQuota;
import com.checkout.backend.support.DatabaseCleaner;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Ola 5A: leer la foto de una boleta. En las pruebas no hay clave de Claude: se prueba lo que no depende de el. */
@SpringBootTest
@AutoConfigureMockMvc
class PhotoDraftsApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 16, 'J', 'F', 'I', 'F'};

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AiQuota quota;

    private String token;

    @BeforeEach
    void setUp() throws Exception {
        token = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        quota.clear();
    }

    @Test
    @DisplayName("Solo acepta imágenes de verdad (por su contenido) y sin Claude responde 503 con un mensaje claro")
    void validatesAndExplains() throws Exception {
        mockMvc.perform(multipart("/api/v1/assistant/photo").file(new MockMultipartFile("image", "boleta.jpg", "image/jpeg",
                        "<script>no soy una foto</script>".getBytes())).header("Authorization", token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("La foto tiene que ser JPG, PNG o WEBP."));
        mockMvc.perform(multipart("/api/v1/assistant/photo").file(new MockMultipartFile("image", "boleta.jpg", "image/jpeg", JPEG))
                        .header("Authorization", token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("no está disponible")));
        mockMvc.perform(multipart("/api/v1/assistant/photo").file(new MockMultipartFile("image", "boleta.jpg", "image/jpeg", JPEG)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Reconoce JPEG, PNG y WEBP por sus primeros bytes")
    void sniffsTheType() {
        assertThat(com.checkout.backend.assistant.service.AssistantServiceTestAccess.type(JPEG)).isEqualTo("image/jpeg");
        assertThat(com.checkout.backend.assistant.service.AssistantServiceTestAccess.type(
                new byte[] {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0})).isEqualTo("image/png");
        assertThat(com.checkout.backend.assistant.service.AssistantServiceTestAccess.type(
                new byte[] {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 0})).isEqualTo("image/webp");
        assertThat(com.checkout.backend.assistant.service.AssistantServiceTestAccess.type("GIF89a......".getBytes())).isNull();
    }
}
