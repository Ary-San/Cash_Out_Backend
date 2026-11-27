package com.checkout.backend.user.twofactor;

import com.checkout.backend.security.RefreshCookie;
import com.checkout.backend.user.dto.AuthResponse;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.service.AuthService;
import com.checkout.backend.user.service.CurrentUserProvider;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * La verificacion en dos pasos de la cuenta propia (/users/me/2fa). Todo pide
 * sesion; el segundo paso del inicio de sesion, que no la tiene, vive en
 * AuthController (POST /auth/2fa/verify).
 */
@RestController
@RequestMapping("/users/me/2fa")
public class TwoFactorController {

    private final TwoFactorService twoFactor;
    private final AuthService auth;
    private final CurrentUserProvider currentUser;
    private final RefreshCookie refreshCookie;

    public TwoFactorController(TwoFactorService twoFactor, AuthService auth, CurrentUserProvider currentUser,
                               RefreshCookie refreshCookie) {
        this.twoFactor = twoFactor;
        this.auth = auth;
        this.currentUser = currentUser;
        this.refreshCookie = refreshCookie;
    }

    /** Lo que se manda para probar quien es: contrasena, o Google si no tiene, y el codigo si ya esta activa. */
    public record Proof(String password, String googleCredential, String code) {
    }

    /** @param session la sesion nueva: al activar se cierran todas, tambien la de este dispositivo */
    public record Enabled(List<String> recoveryCodes, AuthResponse session) {
    }

    public record RecoveryCodes(List<String> recoveryCodes) {
    }

    @GetMapping
    public ResponseEntity<TwoFactorService.Status> status() {
        return ResponseEntity.ok(twoFactor.status(currentUser.requireCurrentUser()));
    }

    @PostMapping("/setup")
    public ResponseEntity<TwoFactorService.Setup> setup(@RequestBody(required = false) Proof proof) {
        Proof p = proof == null ? new Proof(null, null, null) : proof;
        return ResponseEntity.ok(twoFactor.setup(currentUser.requireCurrentUser(), p.password(), p.googleCredential()));
    }

    @PostMapping("/enable")
    public ResponseEntity<Enabled> enable(@RequestBody(required = false) Proof proof, HttpServletRequest http) {
        User user = currentUser.requireCurrentUser();
        List<String> recovery = twoFactor.enable(user, proof == null ? null : proof.code());
        AuthResponse session = auth.issueSession(user);
        // La web guarda el refresh token en una cookie: el cuerpo no lo lleva.
        if (RefreshCookie.requested(http) && session.getRefreshToken() != null) {
            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, refreshCookie.issue(session.getRefreshToken()).toString())
                    .body(new Enabled(recovery, session.toBuilder().refreshToken(null).build()));
        }
        return ResponseEntity.ok(new Enabled(recovery, session));
    }

    @PostMapping("/disable")
    public ResponseEntity<Void> disable(@RequestBody(required = false) Proof proof) {
        Proof p = proof == null ? new Proof(null, null, null) : proof;
        twoFactor.disable(currentUser.requireCurrentUser(), p.password(), p.googleCredential(), p.code());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/recovery-codes")
    public ResponseEntity<RecoveryCodes> regenerate(@RequestBody(required = false) Proof proof) {
        return ResponseEntity.ok(new RecoveryCodes(twoFactor.regenerateRecoveryCodes(currentUser.requireCurrentUser(),
                proof == null ? null : proof.code())));
    }

}
