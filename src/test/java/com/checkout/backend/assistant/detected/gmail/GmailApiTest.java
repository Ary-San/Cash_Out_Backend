package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.support.DatabaseCleaner;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Conectar Gmail y leer los correos del banco, con Google reemplazado por un doble. */
@SpringBootTest
@org.springframework.test.context.TestPropertySource(properties = "detected.auto-register=false")
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "gmail.client-id=client-de-pruebas.apps.googleusercontent.com",
        "gmail.client-secret=secreto-de-pruebas",
        "gmail.redirect-uri=http://localhost:8080/api/v1/gmail/callback",
        "gmail.senders=notificaciones@notificacionesbcp.com.pe,avisos@interbank.pe",
        "gmail.poll-delay-ms=3600000"})
class GmailApiTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId LIMA = ZoneId.of("America/Lima");
    private static final String TODAY = LocalDate.now(LIMA).toString();

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private GmailService service;
    @MockitoBean private GmailClient google;

    private String session;

    @BeforeEach
    void setUp() throws Exception {
        session = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Ana\",\"email\":\"ana@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
        when(google.exchangeCode("codigo-de-google")).thenReturn(new GmailClient.Grant("1//permiso", "ana@gmail.com"));
        when(google.accessToken("1//permiso")).thenReturn("acceso");
    }

    @AfterEach
    void cleanUp() {
        DatabaseCleaner.clean(jdbc);
        service.forgetSeen();
    }

    @Test
    @DisplayName("Conectar arma la direccion de Google con permiso de solo lectura, y la vuelta guarda el permiso cifrado")
    void connectsAndStoresTheGrantEncrypted() throws Exception {
        connect();

        mockMvc.perform(get("/api/v1/gmail").header("Authorization", session))
                .andExpect(jsonPath("$.connected").value(true))
                .andExpect(jsonPath("$.email").value("ana@gmail.com"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        assertThat(jdbc.queryForObject("SELECT refresh_token FROM gmail_connections", String.class)).doesNotContain("permiso");
    }

    @Test
    @DisplayName("Un state inventado o alterado no conecta nada")
    void rejectsAForgedState() throws Exception {
        mockMvc.perform(get("/api/v1/gmail/callback").param("code", "codigo-de-google").param("state", "1.9999999999.abc.firmafalsa"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "http://localhost:5173/perfil?gmail=error"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gmail_connections", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Leer busca solo los remitentes del banco y deja los consumos en la bandeja, sin repetirlos")
    void pollsOnlyBankSendersOnce() throws Exception {
        connect();
        when(google.search(eq("acceso"), contains("from:(notificaciones@notificacionesbcp.com.pe OR avisos@interbank.pe)"))).thenReturn(List.of("m1", "m2"));
        when(google.message("acceso", "m1")).thenReturn(new GmailClient.Message("m1", "BCP Notificaciones <notificaciones@notificacionesbcp.com.pe>",
                "Realizaste un consumo con tu Tarjeta de Débito BCP", Instant.now(), "Realizaste un consumo de S/ 35.90 en TOTTUS LA MOLINA el 06/11"));
        when(google.message("acceso", "m2")).thenReturn(new GmailClient.Message("m2", "BCP Comunica <bcpcomunica@email.bcp.com.pe>",
                "¡Gana un iPhone 18 Pro Max!", Instant.now(), "Compras desde S/ 50.00"));
        long connection = jdbc.queryForObject("SELECT id FROM gmail_connections", Long.class);

        assertThat(service.poll(connection)).isEqualTo(1);
        assertThat(service.poll(connection)).isZero();

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].source").value("EMAIL"))
                .andExpect(jsonPath("$[0].amount").value(35.90))
                .andExpect(jsonPath("$[0].paymentMethod").value("CARD"));
        assertThat(jdbc.queryForObject("SELECT last_checked_at FROM gmail_connections", Object.class)).isNotNull();
    }

    @Test
    @DisplayName("Si Google ya no acepta el permiso, la conexion queda vencida para que reconecte")
    void marksExpiredWhenGoogleRejects() throws Exception {
        connect();
        when(google.accessToken(anyString())).thenThrow(new GmailClient.Revoked("invalid_grant"));

        service.poll(jdbc.queryForObject("SELECT id FROM gmail_connections", Long.class));

        mockMvc.perform(get("/api/v1/gmail").header("Authorization", session)).andExpect(jsonPath("$.status").value("EXPIRED"));
    }

    @Test
    @DisplayName("Desconectar avisa a Google y borra el permiso")
    void disconnectRevokes() throws Exception {
        connect();

        mockMvc.perform(delete("/api/v1/gmail").header("Authorization", session)).andExpect(status().isNoContent());

        verify(google).revoke("1//permiso");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gmail_connections", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Al conectar se lee desde ahora; traer el mes busca desde el dia 1 y no repite lo que ya trajo")
    void connectReadsFromNowAndScanBringsTheMonthOnce() throws Exception {
        connect();
        assertThat(jdbc.queryForObject("SELECT last_checked_at FROM gmail_connections", Object.class)).isNotNull();
        bcpPurchase("m1", "35.90");
        long monthStart = LocalDate.now(LIMA).withDayOfMonth(1).atStartOfDay(LIMA).toEpochSecond();

        scan(false).andExpect(jsonPath("$.read").value(1)).andExpect(jsonPath("$.added").value(1));
        scan(false).andExpect(jsonPath("$.added").value(0));

        verify(google, org.mockito.Mockito.times(2)).search(eq("acceso"), contains("after:" + monthStart));
        mockMvc.perform(get("/api/v1/detected").header("Authorization", session)).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    @DisplayName("Volver a revisar devuelve lo descartado del mes, y lo confirmado no se repite")
    void scanAgainBringsBackDiscardedButNotConfirmed() throws Exception {
        connect();
        bcpPurchase("m1", "35.90");
        when(google.message("acceso", "m2")).thenReturn(new GmailClient.Message("m2", BCP,
                "Realizaste un consumo con tu Tarjeta de Débito BCP", Instant.now(), "Realizaste un consumo de S/ 12.50 en TAMBO"));
        when(google.search(eq("acceso"), anyString())).thenReturn(List.of("m1", "m2"));
        scan(false).andExpect(jsonPath("$.added").value(2));
        long tottus = jdbc.queryForObject("SELECT id FROM detected_movements WHERE amount = 35.90", Long.class);
        long tambo = jdbc.queryForObject("SELECT id FROM detected_movements WHERE amount = 12.50", Long.class);
        mockMvc.perform(post("/api/v1/incomes").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":500,\"source\":\"Mesada\",\"date\":\"" + TODAY + "\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/detected/" + tottus + "/confirm").header("Authorization", session).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"EXPENSE\",\"amount\":35.90,\"date\":\"" + TODAY + "\",\"description\":\"Tottus\",\"category\":\"FOOD\"}"))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/v1/detected/" + tambo + "/discard").header("Authorization", session)).andExpect(status().isNoContent());

        scan(false).andExpect(jsonPath("$.added").value(0));
        scan(true).andExpect(jsonPath("$.added").value(1));

        mockMvc.perform(get("/api/v1/detected").header("Authorization", session))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].amount").value(12.50));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM expenses", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM detected_movements WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(1);
    }

    @Test
    @DisplayName("Sin Gmail conectado no hay mes que revisar")
    void scanWithoutConnectionIsNotFound() throws Exception {
        mockMvc.perform(post("/api/v1/gmail/scan").header("Authorization", session)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("El permiso que pidio una cuenta no lo puede confirmar otra, y el codigo ni se canjea")
    void rejectsAGrantConfirmedByAnotherAccount() throws Exception {
        String otra = "Bearer " + JSON.readTree(mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Beto\",\"email\":\"beto@utec.edu.pe\",\"password\":\"Secreto123!\"}"))
                .andReturn().getResponse().getContentAsString()).get("accessToken").asString();
        String ticket = ticketFor(session);

        confirm(otra, ticket).andExpect(status().isForbidden());

        verify(google, org.mockito.Mockito.never()).exchangeCode(anyString());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gmail_connections", Integer.class)).isZero();
        // El ticket se gasta en el intento: ni el dueno lo puede reusar despues.
        confirm(session, ticket).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Desde la app, el permiso vuelve a la app con el ticket, y la app lo confirma con su sesion")
    void returnsToTheApp() throws Exception {
        String back = "exp://u.expo.dev/5930c07c-ca42-46f2-bec7-68cec6413b5f/--/settings/gmail?channel-name=main";
        String url = JSON.readTree(mockMvc.perform(post("/api/v1/gmail/connect").header("Authorization", session)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"returnTo\":\"" + back + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("url").asString();
        String state = URLDecoder.decode(url.replaceAll(".*[?&]state=([^&]+).*", "$1"), StandardCharsets.UTF_8);

        String location = mockMvc.perform(get("/api/v1/gmail/callback").param("code", "codigo-de-google").param("state", state))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader("Location");
        assertThat(location).startsWith(back + "&gmail=confirmar&ticket=");
        String ticket = URLDecoder.decode(location.replaceAll(".*[?&]ticket=([^&]+).*", "$1"), StandardCharsets.UTF_8);
        confirm(session, ticket).andExpect(status().isOk()).andExpect(jsonPath("$.connected").value(true));

        // Si cancela en Google, tambien vuelve a la app.
        assertThat(mockMvc.perform(get("/api/v1/gmail/callback").param("error", "access_denied").param("state", state))
                .andReturn().getResponse().getHeader("Location")).isEqualTo(back + "&gmail=cancelado");
    }

    @Test
    @DisplayName("Una vuelta que no abre esta app se rechaza: el ticket no puede irse a otro lado")
    void rejectsForeignReturnTargets() throws Exception {
        for (String foreign : List.of("https://evil.example/robar", "exp://192.168.1.66:8081/--/settings/gmail",
                "exp://u.expo.dev/5930c07c-ca42-46f2-bec7-68cec6413b5f-otro/--/x", "javascript:alert(1)")) {
            mockMvc.perform(post("/api/v1/gmail/connect").header("Authorization", session)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"returnTo\":\"" + foreign + "\"}"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/v1/gmail/connect").header("Authorization", session)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"returnTo\":\"cashoutmobilefront://settings/gmail\"}"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Un ticket inventado no conecta nada")
    void rejectsAnInventedTicket() throws Exception {
        confirm(session, "ticket-que-nadie-emitio").andExpect(status().isBadRequest());

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gmail_connections", Integer.class)).isZero();
    }

    @Test
    @DisplayName("Volver a leer el mes no vuelve a bajar los correos que ya conoce, y si Google limita la cuota lo dice")
    void scanSkipsKnownMailAndExplainsTheQuota() throws Exception {
        connect();
        when(google.search(eq("acceso"), anyString())).thenReturn(List.of("m1", "promo"));
        when(google.message("acceso", "m1")).thenReturn(new GmailClient.Message("m1", BCP,
                "Realizaste un consumo con tu Tarjeta de Débito BCP", Instant.now(), "Realizaste un consumo de S/ 35.90 en TOTTUS"));
        when(google.message("acceso", "promo")).thenReturn(new GmailClient.Message("promo", BCP, "¡Gana un iPhone!", Instant.now(), "Promoción"));

        scan(false).andExpect(jsonPath("$.added").value(1));
        scan(false).andExpect(jsonPath("$.added").value(0));
        // Ni el consumo (ya en la bandeja) ni la promocion se piden otra vez.
        verify(google, org.mockito.Mockito.times(1)).message("acceso", "m1");
        verify(google, org.mockito.Mockito.times(1)).message("acceso", "promo");

        when(google.search(eq("acceso"), anyString())).thenReturn(List.of("m1", "promo", "nuevo"));
        when(google.message("acceso", "nuevo")).thenThrow(new GmailClient.RateLimited("cuota"));
        mockMvc.perform(post("/api/v1/gmail/scan").param("again", "false").header("Authorization", session))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("vuelve a intentarlo en un minuto")));
    }

    @Test
    @DisplayName("Un consumo en LISTO UTEC llega como comida y dice qué es: Listo (minimarket), no educación")
    void merchantDefinesTheCategory() throws Exception {
        connect();
        when(google.search(eq("acceso"), anyString())).thenReturn(List.of("m1"));
        when(google.message("acceso", "m1")).thenReturn(new GmailClient.Message("m1", BCP,
                "Realizaste un consumo con tu Tarjeta de Débito BCP", Instant.now(),
                "Realizaste un consumo de S/ 8.50 con tu Tarjeta de Debito BCP en LISTO UTEC."));
        scan(false).andExpect(jsonPath("$.added").value(1));

        assertThat(jdbc.queryForObject("SELECT description FROM detected_movements", String.class)).isEqualTo("Listo (minimarket)");
        assertThat(jdbc.queryForObject("SELECT category FROM detected_movements", String.class)).isEqualTo("FOOD");
    }

    @Test
    @DisplayName("Una constancia de pago de servicio sin empresa reconocida entra igual, y 'Volver a revisar' la vuelve a leer")
    void servicePaymentWithoutCompany() throws Exception {
        connect();
        when(google.search(eq("acceso"), anyString())).thenReturn(List.of("s1"));
        when(google.message("acceso", "s1")).thenReturn(new GmailClient.Message("s1", BCP,
                "ENVIO AUTOMATICO - CONSTANCIA DE PAGO DE SERVICIO - BANCA MOVIL BCP", Instant.now(),
                "Pagaste un servicio desde Banca Movil BCP\nLUZ DEL SUR\nMonto pagado S/ 58.65"));
        scan(false).andExpect(jsonPath("$.added").value(1));
        assertThat(jdbc.queryForObject("SELECT description FROM detected_movements", String.class)).isEqualTo("Pago de servicio");

        // Sin Claude en las pruebas vuelve a quedar generica, pero se volvio a leer (no se quedo la vieja).
        long before = jdbc.queryForObject("SELECT id FROM detected_movements", Long.class);
        scan(true).andExpect(jsonPath("$.added").value(1));
        assertThat(jdbc.queryForObject("SELECT id FROM detected_movements", Long.class)).isNotEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM detected_movements", Integer.class)).isEqualTo(1);
    }

    private static final String BCP = "BCP Notificaciones <notificaciones@notificacionesbcp.com.pe>";

    private void bcpPurchase(String id, String amount) {
        when(google.search(eq("acceso"), any())).thenReturn(List.of(id));
        when(google.message("acceso", id)).thenReturn(new GmailClient.Message(id, BCP,
                "Realizaste un consumo con tu Tarjeta de Débito BCP", Instant.now(), "Realizaste un consumo de S/ " + amount + " en TOTTUS LA MOLINA"));
    }

    private org.springframework.test.web.servlet.ResultActions scan(boolean again) throws Exception {
        return mockMvc.perform(post("/api/v1/gmail/scan").param("again", String.valueOf(again)).header("Authorization", session))
                .andExpect(status().isOk());
    }

    /**
     * Pide el permiso y vuelve de Google: devuelve el ticket con el que la web
     * confirma la conexion. La vuelta de Google todavia no guarda nada.
     */
    private String ticketFor(String who) throws Exception {
        String url = JSON.readTree(mockMvc.perform(post("/api/v1/gmail/connect").header("Authorization", who))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).get("url").asString();
        assertThat(url).startsWith("https://accounts.google.com/").contains("gmail.readonly").contains("access_type=offline");
        String state = URLDecoder.decode(url.replaceAll(".*[?&]state=([^&]+).*", "$1"), StandardCharsets.UTF_8);
        String location = mockMvc.perform(get("/api/v1/gmail/callback").param("code", "codigo-de-google").param("state", state))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader("Location");
        assertThat(location).startsWith("http://localhost:5173/perfil?gmail=confirmar&ticket=");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM gmail_connections", Integer.class)).isZero();
        return URLDecoder.decode(location.replaceAll(".*[?&]ticket=([^&]+).*", "$1"), StandardCharsets.UTF_8);
    }

    private void connect() throws Exception {
        confirm(session, ticketFor(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected").value(true));
    }

    private org.springframework.test.web.servlet.ResultActions confirm(String who, String ticket) throws Exception {
        return mockMvc.perform(post("/api/v1/gmail/confirm").header("Authorization", who)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"ticket\":\"" + ticket + "\"}"));
    }
}
