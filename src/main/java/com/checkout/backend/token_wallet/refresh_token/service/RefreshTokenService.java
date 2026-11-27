package com.checkout.backend.token_wallet.refresh_token.service;

import com.checkout.backend.security.RevokedSessions;

import com.checkout.backend.exceptions.UnauthenticatedException;
import com.checkout.backend.security.JwtProperties;
import com.checkout.backend.security.OpaqueTokens;
import com.checkout.backend.token_wallet.refresh_token.model.RefreshToken;
import com.checkout.backend.token_wallet.refresh_token.repository.RefreshTokenRepository;
import com.checkout.backend.user.model.User;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Emite, valida y rota los tokens de refresco.
 *
 * El token de refresco es opaco, no un JWT: no tiene que transportar
 * informacion, solo servir de llave contra una fila. Eso lo hace revocable, que
 * es justo lo que el token de acceso no puede ser.
 *
 * En la tabla se guarda su SHA-256, nunca el token. Es el mismo criterio que
 * con una contrasena: quien consiga leer la base no puede hacerse pasar por
 * nadie. No lleva salt ni bcrypt porque el token ya es un valor aleatorio de 256
 * bits, y contra eso un diccionario no sirve de nada.
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    /** 32 bytes de entropia: adivinarlo no es un ataque viable. */
    private static final int TOKEN_BYTES = 32;

    private final RefreshTokenRepository refreshTokenRepository;
    private final RefreshTokenFamilyRevoker familyRevoker;
    private final JwtProperties properties;
    private final SessionClient client;
    private final RevokedSessions revokedSessions;
    private final SecureRandom random = new SecureRandom();

    /** Hasta cuando un dispositivo y lugar ya vistos no se avisan como nuevos. */
    static final java.time.Duration KNOWN_FOR = java.time.Duration.ofDays(90);

    public RefreshTokenService(RefreshTokenRepository refreshTokenRepository,
                               RefreshTokenFamilyRevoker familyRevoker,
                               JwtProperties properties,
                               SessionClient client,
                               RevokedSessions revokedSessions) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.familyRevoker = familyRevoker;
        this.properties = properties;
        this.client = client;
        this.revokedSessions = revokedSessions;
    }

    /**
     * Un token emitido y la sesion a la que pertenece.
     *
     * @param unfamiliar sesion nueva desde un dispositivo o lugar que el usuario no
     *                   uso en los ultimos 90 dias (y no es su primera sesion): se avisa por correo
     */
    public record Issued(String token, String sessionId, boolean unfamiliar, String device, String location) {
    }

    /**
     * Emite un token nuevo y guarda su hash.
     *
     * @return el token en claro, que es la unica vez que existe fuera del
     *         cliente: despues de esto solo queda el hash
     */
    @Transactional
    public String issue(User user) {
        return issueFor(user, null).token();
    }

    /**
     * Emite un token: de una sesion nueva (un inicio de sesion) o de la misma sesion
     * que se esta renovando, que conserva su id, su dispositivo y su inicio.
     *
     * @param continuing el token que se acaba de rotar, o null si es un inicio de sesion
     */
    @Transactional
    public Issued issueFor(User user, RefreshToken continuing) {
        String token = OpaqueTokens.generate(random, TOKEN_BYTES);
        SessionClient.Info info = client.current();
        LocalDateTime now = LocalDateTime.now();

        boolean fresh = continuing == null || continuing.getSessionId() == null;
        String sessionId = fresh ? java.util.UUID.randomUUID().toString() : continuing.getSessionId();
        String device = info.device() != null ? info.device() : continuing == null ? null : continuing.getDevice();
        String location = info.location() != null ? info.location() : continuing == null ? null : continuing.getLocation();
        LocalDateTime startedAt = fresh ? now
                : continuing.getSessionStartedAt() != null ? continuing.getSessionStartedAt() : continuing.getCreatedAt();

        // Se mira antes de guardar: la fila nueva no cuenta como "ya visto".
        boolean unfamiliar = continuing == null && device != null && location != null
                && refreshTokenRepository.existsByUserId(user.getId())
                && !refreshTokenRepository.seenFrom(user.getId(), device, location, now.minus(KNOWN_FOR));

        refreshTokenRepository.save(RefreshToken.builder()
                .user(user)
                .tokenHash(OpaqueTokens.hash(token))
                .expiresAt(now.plus(properties.expirationRefresh()))
                .sessionId(sessionId)
                .device(device)
                .ipAddress(info.ip() != null ? info.ip() : continuing == null ? null : continuing.getIpAddress())
                .location(location)
                .sessionStartedAt(startedAt)
                .lastUsedAt(now)
                .build());

        return new Issued(token, sessionId, unfamiliar, device, location);
    }

    /**
     * Canjea un token por otro y devuelve su dueno.
     *
     * Rota siempre: el token entregado se revoca y se emite uno nuevo. Sin
     * rotacion, un token robado sirve hasta que caduca; con rotacion, en cuanto
     * el dueno legitimo lo usa el del ladron deja de valer.
     *
     * Hay dos formas de que un canje no prospere y no significan lo mismo:
     *
     * <ul>
     *   <li><b>Reutilizacion.</b> El token llega ya revocado. Es la senal
     *       clasica de que alguien tiene una copia: el legitimo ya lo roto y el
     *       viejo solo puede estar en manos de un tercero. Se revoca la familia
     *       entera y el usuario vuelve a entrar, que es el precio correcto ante
     *       esa sospecha. La revocacion va en una transaccion aparte
     *       ({@link RefreshTokenFamilyRevoker}) porque esta se deshace con la
     *       excepcion que viene justo despues.</li>
     *   <li><b>Carrera.</b> El token llega vivo pero otra peticion lo canjea
     *       primero. No es un ataque: es un cliente que disparo dos veces, o
     *       dos pestanas. Se rechaza solo esta peticion y la sesion del ganador
     *       sigue viva. Revocar la familia aqui echaria de la aplicacion a un
     *       usuario legitimo por hacer doble clic.</li>
     * </ul>
     */
    @Transactional
    public User rotate(String presentedToken) {
        return rotateSession(presentedToken).getUser();
    }

    /** Lo mismo, pero devuelve el token rotado: su sesion sigue en el que se emita despues. */
    @Transactional
    public RefreshToken rotateSession(String presentedToken) {
        RefreshToken stored = refreshTokenRepository.findByTokenHash(OpaqueTokens.hash(presentedToken))
                .orElseThrow(() -> new UnauthenticatedException("El token de refresco no es valido."));

        if (stored.getRevokedAt() != null) {
            log.warn("Reutilizacion de un refresh token ya revocado del usuario {}. "
                    + "Se revoca la familia completa.", stored.getUser().getId());
            familyRevoker.revokeFamily(stored.getUser().getId());
            throw new UnauthenticatedException("El token de refresco no es valido.");
        }

        if (!stored.isActive()) {
            throw new UnauthenticatedException("El token de refresco expiro.");
        }

        // Compare-and-set: la base decide quien gana. Comprobar arriba y
        // escribir aqui sin esta condicion dejaria pasar a los dos.
        LocalDateTime now = LocalDateTime.now();
        User owner = stored.getUser();
        if (refreshTokenRepository.revokeIfActive(stored.getId(), now) == 0) {
            log.info("Canje simultaneo del mismo refresh token del usuario {}. "
                    + "Gana la otra peticion.", owner.getId());
            throw new UnauthenticatedException("El token de refresco no es valido.");
        }

        // La base ya lo tiene revocado; esto alinea la entidad cargada.
        stored.setRevokedAt(now);
        return stored;
    }

    /**
     * Cierra la sesion revocando el token presentado.
     *
     * Un token desconocido no da error: el efecto que el cliente pide — que ese
     * token deje de servir — ya se cumple. Responder distinto convertiria el
     * logout en una forma de averiguar que tokens existen.
     */
    @Transactional
    public void revoke(String presentedToken) {
        refreshTokenRepository.findByTokenHash(OpaqueTokens.hash(presentedToken))
                .filter(token -> token.getRevokedAt() == null)
                .ifPresent(token -> {
                    token.setRevokedAt(LocalDateTime.now());
                    revokedSessions.add(java.util.List.of(token.getSessionId() == null ? "" : token.getSessionId()));
                });
    }

    /** Revoca todo lo del usuario: cerrar sesion en todos los dispositivos. */
    @Transactional
    public int revokeAll(User user) {
        // Que los tokens de acceso de esas sesiones tambien dejen de servir ya.
        revokedSessions.add(activeSessions(user).stream().map(RefreshToken::getSessionId).toList());
        return refreshTokenRepository.revokeAllByUserId(user.getId(), LocalDateTime.now());
    }

    /** Las sesiones vivas del usuario, de la usada mas recientemente a la mas vieja. */
    @Transactional(readOnly = true)
    public java.util.List<RefreshToken> activeSessions(User user) {
        return refreshTokenRepository.findActive(user.getId(), LocalDateTime.now());
    }

    /**
     * Cierra una sesion: su refresh token deja de renovar y su token de acceso deja de
     * entrar en el acto. Los ids "t123" son tokens de antes de V19, sin sesion.
     *
     * @return false si no habia una sesion viva con ese id del usuario
     */
    @Transactional
    public boolean revokeSession(User user, String sessionId) {
        LocalDateTime now = LocalDateTime.now();
        if (sessionId.startsWith("t") && sessionId.substring(1).chars().allMatch(Character::isDigit) && sessionId.length() > 1) {
            return refreshTokenRepository.revokeLegacy(user.getId(), Long.parseLong(sessionId.substring(1)), now) > 0;
        }
        int revoked = refreshTokenRepository.revokeSession(user.getId(), sessionId, now);
        if (revoked > 0) {
            revokedSessions.add(java.util.List.of(sessionId));
        }
        return revoked > 0;
    }

    /** Cierra todas las sesiones menos la indicada (la de quien pide). */
    @Transactional
    public int revokeOthers(User user, String keepSessionId) {
        int closed = 0;
        for (RefreshToken token : activeSessions(user)) {
            if (keepSessionId != null && keepSessionId.equals(token.getSessionId())) {
                continue;
            }
            closed += revokeSession(user, token.getSessionId() == null ? "t" + token.getId() : token.getSessionId()) ? 1 : 0;
        }
        return closed;
    }

}
