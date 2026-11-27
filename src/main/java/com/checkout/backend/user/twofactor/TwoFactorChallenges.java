package com.checkout.backend.user.twofactor;

import com.checkout.backend.security.OpaqueTokens;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Los desafios del inicio de sesion con verificacion en dos pasos.
 *
 * La contrasena (o Google) ya se comprobo, pero todavia no hay tokens: queda un
 * desafio opaco, de un solo uso y con vida corta, que solo sirve para presentar
 * el codigo. Asi el segundo paso no repite la contrasena por la red, y quien no
 * tiene el codigo no tiene nada que hacer con el desafio.
 *
 * Tiene un tope de intentos propio: seis digitos son un millon de opciones, y sin
 * tope bastaria con insistir. Pasado el tope, hay que volver a poner la contrasena.
 *
 * En memoria, como los demas conteos: con una sola tarea en ECS alcanza, y un
 * reinicio solo obliga a volver a entrar.
 */
@Component
public class TwoFactorChallenges {

    static final Duration LIFETIME = Duration.ofMinutes(5);
    static final int MAX_ATTEMPTS = 5;

    private record Challenge(long userId, Instant expiresAt, int attempts) {
    }

    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public TwoFactorChallenges(Clock clock) {
        this.clock = clock;
    }

    public String create(long userId) {
        Instant now = Instant.now(clock);
        challenges.values().removeIf(challenge -> challenge.expiresAt().isBefore(now));
        String token = OpaqueTokens.generate(random, 32);
        challenges.put(token, new Challenge(userId, now.plus(LIFETIME), 0));
        return token;
    }

    /** De quien es el desafio, si sigue vivo y le quedan intentos. */
    public Optional<Long> owner(String token) {
        if (token == null) {
            return Optional.empty();
        }
        Challenge challenge = challenges.get(token);
        if (challenge == null || challenge.expiresAt().isBefore(Instant.now(clock))) {
            challenges.remove(token);
            return Optional.empty();
        }
        return Optional.of(challenge.userId());
    }

    /** Un codigo incorrecto: cuenta el intento y, al llegar al tope, el desafio muere. */
    public void fail(String token) {
        challenges.computeIfPresent(token, (key, challenge) ->
                challenge.attempts() + 1 >= MAX_ATTEMPTS ? null
                        : new Challenge(challenge.userId(), challenge.expiresAt(), challenge.attempts() + 1));
    }

    /** El codigo fue correcto: el desafio ya no sirve. */
    public void consume(String token) {
        challenges.remove(token);
    }

    /** Lo usan las pruebas. */
    public void clear() {
        challenges.clear();
    }

}
