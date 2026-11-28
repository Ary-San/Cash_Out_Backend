package com.checkout.backend.notification.push;

import com.checkout.backend.exceptions.InvalidRequestException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Notificaciones push: cada aviso de la campanita sale tambien a la barra del
 * celular, en los celulares con la app instalada y la sesion abierta. El envio va
 * en otro hilo: si Expo tarda o falla, el aviso de la campanita ya quedo guardado.
 */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    /** Los tokens de Expo: ExponentPushToken[...] o ExpoPushToken[...]. */
    private static final String TOKEN = "^Expo(nent)?PushToken\\[[A-Za-z0-9_-]{10,100}\\]$";

    private final PushTokenRepository tokens;
    private final ExpoPushClient expo;
    private final Executor executor;
    private final Clock clock;
    private final boolean enabled;

    public PushService(PushTokenRepository tokens, ExpoPushClient expo, @Qualifier("mailExecutor") Executor executor, Clock clock,
                       @Value("${app.push.enabled:true}") boolean enabled) {
        this.tokens = tokens;
        this.expo = expo;
        this.executor = executor;
        this.clock = clock;
        this.enabled = enabled;
    }

    /**
     * Guarda (o renueva) el token de este celular, atado a la sesion actual. Si el
     * celular ya estaba con otra cuenta, pasa a esta: solo recibe los avisos de quien
     * tiene la sesion abierta en el.
     */
    @Transactional
    public void register(long userId, String token, String platform, String sessionId) {
        if (token == null || !token.matches(TOKEN)) {
            throw new InvalidRequestException("El token de notificaciones no es válido.");
        }
        PushToken.Platform p;
        try {
            p = PushToken.Platform.valueOf(platform == null ? "" : platform.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException("La plataforma tiene que ser android o ios.");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        PushToken row = tokens.findByToken(token).orElseGet(() -> {
            PushToken created = new PushToken();
            created.setToken(token);
            created.setCreatedAt(now);
            return created;
        });
        row.setUserId(userId);
        row.setPlatform(p);
        row.setSessionId(sessionId);
        row.setLastSeenAt(now);
        tokens.save(row);
    }

    /** Al cerrar sesion en el celular, o al desactivar los avisos. */
    @Transactional
    public void unregister(long userId, String token) {
        if (token != null) {
            tokens.deleteOwn(userId, token);
        }
    }

    /** Manda el aviso a los celulares del usuario, sin esperar la respuesta de Expo. */
    public void send(long userId, String title, String body, String link) {
        if (!enabled) {
            return;
        }
        executor.execute(() -> {
            try {
                List<String> live = tokens.findLiveTokens(userId, LocalDateTime.now());
                if (live.isEmpty()) {
                    return;
                }
                Map<String, Object> data = link == null ? Map.of() : Map.of("link", link);
                List<String> gone = expo.send(live.stream().map(t -> new ExpoPushClient.Message(t, title, body, data)).toList());
                if (!gone.isEmpty()) {
                    tokens.deleteTokens(gone);
                }
            } catch (RuntimeException e) {
                log.warn("No se pudo mandar el push al usuario {}: {}", userId, e.getMessage());
            }
        });
    }
}
