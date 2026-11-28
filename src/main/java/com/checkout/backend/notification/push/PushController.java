package com.checkout.backend.notification.push;

import com.checkout.backend.security.JwtTokenProvider;
import com.checkout.backend.user.service.CurrentUserProvider;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** El celular registra su token de notificaciones al entrar y lo quita al salir. */
@RestController
@RequestMapping("/users/me/push-tokens")
public class PushController {

    private final PushService push;
    private final CurrentUserProvider currentUser;
    private final JwtTokenProvider tokenProvider;

    public PushController(PushService push, CurrentUserProvider currentUser, JwtTokenProvider tokenProvider) {
        this.push = push;
        this.currentUser = currentUser;
        this.tokenProvider = tokenProvider;
    }

    public record TokenRequest(String token, String platform) {
    }

    @PostMapping
    public ResponseEntity<Void> register(@RequestBody TokenRequest request, HttpServletRequest http) {
        push.register(currentUser.requireCurrentUser().getId(), request == null ? null : request.token(),
                request == null ? null : request.platform(), currentSession(http));
        return ResponseEntity.noContent().build();
    }

    /** POST y no DELETE: un DELETE con cuerpo no siempre pasa por el proxy de Vercel. */
    @PostMapping("/remove")
    public ResponseEntity<Void> remove(@RequestBody TokenRequest request) {
        push.unregister(currentUser.requireCurrentUser().getId(), request == null ? null : request.token());
        return ResponseEntity.noContent().build();
    }

    private String currentSession(HttpServletRequest http) {
        String header = http.getHeader("Authorization");
        if (header == null || header.length() < 8) {
            return null;
        }
        Claims claims = tokenProvider.parseToken(header.substring(7).strip());
        return claims == null ? null : tokenProvider.extractSessionId(claims);
    }
}
