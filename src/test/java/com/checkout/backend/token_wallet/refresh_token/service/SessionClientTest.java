package com.checkout.backend.token_wallet.refresh_token.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Como se nombra el dispositivo, el lugar y la IP de una sesion. */
class SessionClientTest {

    @Test
    @DisplayName("El dispositivo: navegador y sistema del User-Agent, o la app con su modelo")
    void device() {
        assertThat(SessionClient.device(null, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"))
                .isEqualTo("Chrome en Windows");
        assertThat(SessionClient.device(null, "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 Version/18.1 Mobile/15E148 Safari/604.1"))
                .isEqualTo("Safari en iPhone");
        assertThat(SessionClient.device(null, "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Gecko/20100101 Firefox/132.0")).isEqualTo("Firefox en Mac");
        assertThat(SessionClient.device(null, "Mozilla/5.0 (Windows NT 10.0) Chrome/131.0 Safari/537.36 Edg/131.0")).isEqualTo("Edge en Windows");
        assertThat(SessionClient.device("android; Pixel 7", "okhttp/4.12.0")).isEqualTo("App Cash-Out en Android (Pixel 7)");
        assertThat(SessionClient.device("ios; iPhone 15", null)).isEqualTo("App Cash-Out en iPhone (iPhone 15)");
        assertThat(SessionClient.device(null, null)).isNull();
    }

    @Test
    @DisplayName("El lugar: en Peru distrito y region; fuera, ciudad y pais; sin datos, null")
    void location() {
        assertThat(SessionClient.location("Miraflores", "LIM", "PE")).isEqualTo("Miraflores, Lima");
        assertThat(SessionClient.location("San%20Juan%20de%20Lurigancho", "LMA", "PE")).isEqualTo("San Juan de Lurigancho, Lima");
        assertThat(SessionClient.location("Lima", "LIM", "PE")).isEqualTo("Lima, Perú");
        assertThat(SessionClient.location("Arequipa", "ARE", "PE")).isEqualTo("Arequipa, Perú");
        assertThat(SessionClient.location(null, "CUS", "PE")).isEqualTo("Cusco, Perú");
        assertThat(SessionClient.location("Santiago", "RM", "CL")).isEqualTo("Santiago, Chile");
        assertThat(SessionClient.location(null, null, null)).isNull();
    }

    @Test
    @DisplayName("La IP se muestra tapada a medias")
    void maskIp() {
        assertThat(SessionClient.maskIp("190.235.12.34")).isEqualTo("190.235.•.•");
        assertThat(SessionClient.maskIp("2800:200:e840:1d2::1")).isEqualTo("2800:200:…");
        assertThat(SessionClient.maskIp(null)).isNull();
    }

}
