package com.checkout.backend.security;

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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Probar contrasenas en serie se corta antes de llegar a ninguna parte.
 *
 * Los limites estan apagados en el resto de la suite (ver src/test/resources),
 * porque ahi se registran decenas de usuarios y se fallan contrasenas a
 * proposito desde la misma direccion. Aqui se encienden para probar justo eso.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "security.rate-limit.enabled=true")
class LoginThrottlingTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private RateLimiter rateLimiter;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andExpect(status().isCreated());
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        rateLimiter.clear();
    }

    @Test
    @DisplayName("Despues de varios intentos fallidos el login responde 429, y la contrasena correcta tampoco pasa hasta que se cumpla la espera")
    void stopsGuessingPasswords() throws Exception {
        for (int attempt = 0; attempt < 10; attempt++) {
            login("Incorrecta1!").andExpect(status().isUnauthorized());
        }

        login("Incorrecta1!").andExpect(status().isTooManyRequests());
        // Tambien al dueno: el servidor no sabe quien es quien hasta comprobar la
        // contrasena, y comprobarla es exactamente lo que no quiere seguir haciendo.
        login("Secreto123!").andExpect(status().isTooManyRequests());

        rateLimiter.clear();
        login("Secreto123!").andExpect(status().isOk());
    }

    @Test
    @DisplayName("Crear cuentas en serie desde la misma red tambien se corta")
    void stopsCreatingAccountsInBulk() throws Exception {
        // Una cuenta nueva estrena fichas y cupo de IA: crearlas en serie sale gratis
        // para quien lo hace y caro para los creditos de Anthropic.
        // Ana ya se registro en setUp: es la primera de la ventana.
        int limit = com.checkout.backend.user.controller.AuthController.REGISTER_PER_IP;
        for (int account = 1; account < limit; account++) {
            register("nueva" + account + "@utec.edu.pe").andExpect(status().isCreated());
        }

        register("una-mas@utec.edu.pe").andExpect(status().isTooManyRequests());
    }

    private ResultActions login(String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"ana@utec.edu.pe\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions register(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Persona\",\"email\":\"" + email + "\",\"password\":\"Secreto123!\"}"));
    }

}
