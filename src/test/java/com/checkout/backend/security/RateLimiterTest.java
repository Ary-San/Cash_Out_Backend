package com.checkout.backend.security;

import com.checkout.backend.exceptions.TooManyRequestsException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** El techo de intentos por clave y por ventana de tiempo. */
class RateLimiterTest {

    private static final Duration WINDOW = Duration.ofMinutes(5);

    /** Un reloj que se puede adelantar: la ventana se prueba moviendo el tiempo, no esperandolo. */
    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2026-11-27T10:00:00Z");

        @Override public ZoneId getZone() {
            return ZoneId.of("America/Lima");
        }

        @Override public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override public Instant instant() {
            return now;
        }

        void advance(Duration amount) {
            now = now.plus(amount);
        }
    }

    @Test
    @DisplayName("Deja pasar hasta el tope, corta despues y vuelve a empezar cuando pasa la ventana")
    void countsPerWindow() {
        MovableClock clock = new MovableClock();
        RateLimiter limiter = new RateLimiter(clock, true);

        assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isTrue();
        assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isTrue();
        assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isTrue();
        assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isFalse();
        // Otra clave tiene su propio conteo: el ataque a una cuenta no bloquea a las demas.
        assertThat(limiter.tryAcquire("login:beto", 3, WINDOW)).isTrue();

        clock.advance(WINDOW.plusSeconds(1));

        assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isTrue();
    }

    @Test
    @DisplayName("check lanza 429 con el mensaje que recibe")
    void checkFailsWithTooManyRequests() {
        RateLimiter limiter = new RateLimiter(new MovableClock(), true);
        limiter.check("codigo:+51999888777", 1, WINDOW, "Espera un rato.");

        assertThatThrownBy(() -> limiter.check("codigo:+51999888777", 1, WINDOW, "Espera un rato."))
                .isInstanceOf(TooManyRequestsException.class)
                .hasMessage("Espera un rato.");
    }

    @Test
    @DisplayName("Apagado no limita nada: es lo que usan las pruebas de la suite")
    void disabledLetsEverythingThrough() {
        RateLimiter limiter = new RateLimiter(new MovableClock(), false);

        for (int attempt = 0; attempt < 50; attempt++) {
            assertThat(limiter.tryAcquire("login:ana", 3, WINDOW)).isTrue();
        }
    }

}
