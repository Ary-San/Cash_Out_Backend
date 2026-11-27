package com.checkout.backend.token_wallet.refresh_token.controller;

import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.security.JwtTokenProvider;
import com.checkout.backend.token_wallet.refresh_token.model.RefreshToken;
import com.checkout.backend.token_wallet.refresh_token.service.RefreshTokenService;
import com.checkout.backend.token_wallet.refresh_token.service.SessionClient;
import com.checkout.backend.user.connections.ConnectionService;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.service.CurrentUserProvider;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Las sesiones activas de la cuenta propia: desde que dispositivo y lugar
 * aproximado, cuando se usaron por ultima vez, y cerrarlas una por una o todas
 * menos la actual.
 */
@RestController
@RequestMapping("/users/me/sessions")
public class SessionController {

    private final RefreshTokenService refreshTokens;
    private final CurrentUserProvider currentUser;
    private final JwtTokenProvider tokenProvider;
    private final ConnectionService connections;

    public SessionController(RefreshTokenService refreshTokens, CurrentUserProvider currentUser,
                             JwtTokenProvider tokenProvider, ConnectionService connections) {
        this.refreshTokens = refreshTokens;
        this.currentUser = currentUser;
        this.tokenProvider = tokenProvider;
        this.connections = connections;
    }

    /**
     * @param id       el id para cerrarla (uno "t123" es una sesion de antes de que se guardara el detalle)
     * @param ip       tapada a medias ("190.235.•.•")
     * @param location aproximada, por la IP; null si no se supo
     * @param current  es la sesion desde la que se pregunta
     */
    public record SessionResponse(String id, String device, String location, String ip, OffsetDateTime startedAt,
                                  OffsetDateTime lastUsedAt, boolean current) {
    }

    @GetMapping
    public ResponseEntity<List<SessionResponse>> list(HttpServletRequest http) {
        User user = currentUser.requireCurrentUser();
        String current = currentSession(http);
        return ResponseEntity.ok(refreshTokens.activeSessions(user).stream()
                .map(token -> toResponse(token, current))
                // La actual primero; el resto, de la usada mas recientemente a la mas vieja.
                .sorted((a, b) -> Boolean.compare(b.current(), a.current()))
                .toList());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> close(@PathVariable String id) {
        if (!refreshTokens.revokeSession(currentUser.requireCurrentUser(), id)) {
            throw new ResourceNotFoundException("Sesión", id);
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * Cierra todas menos la de quien pide, y tambien WhatsApp y el atajo: no usan
     * sesion, asi que si los creo un intruso, cerrar sesiones solo no lo saca.
     *
     * @return closed: sesiones cerradas; connections: accesos cortados (WhatsApp, atajo)
     */
    @PostMapping("/close-others")
    public ResponseEntity<Map<String, Integer>> closeOthers(HttpServletRequest http) {
        User user = currentUser.requireCurrentUser();
        int closed = refreshTokens.revokeOthers(user, currentSession(http));
        int cut = connections.closeAccessPoints(user);
        return ResponseEntity.ok(Map.of("closed", closed, "connections", cut));
    }

    private SessionResponse toResponse(RefreshToken token, String current) {
        String id = token.getSessionId() == null ? "t" + token.getId() : token.getSessionId();
        return new SessionResponse(id, token.getDevice(), token.getLocation(), SessionClient.maskIp(token.getIpAddress()),
                withZone(token.getSessionStartedAt() != null ? token.getSessionStartedAt() : token.getCreatedAt()),
                withZone(token.getLastUsedAt() != null ? token.getLastUsedAt() : token.getCreatedAt()),
                token.getSessionId() != null && token.getSessionId().equals(current));
    }

    /**
     * Las horas se guardan en la zona del servidor (UTC en AWS, Lima en local): con
     * su desfase, cada front calcula bien "hace 5 min" sin adivinar la zona.
     */
    private static OffsetDateTime withZone(LocalDateTime time) {
        return time == null ? null : time.atZone(ZoneId.systemDefault()).toOffsetDateTime();
    }

    /** La sesion del token de acceso de esta peticion (ya validado por el filtro). */
    private String currentSession(HttpServletRequest http) {
        String header = http.getHeader("Authorization");
        if (header == null || header.length() < 8) {
            return null;
        }
        Claims claims = tokenProvider.parseToken(header.substring(7).strip());
        return claims == null ? null : tokenProvider.extractSessionId(claims);
    }

}
