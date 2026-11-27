package com.checkout.backend.user.service;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.UnauthenticatedException;
import com.checkout.backend.security.RateLimiter;
import com.checkout.backend.security.google.GoogleIdentity;
import com.checkout.backend.security.google.GoogleTokenVerifier;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.twofactor.TwoFactorCodes;
import java.time.Duration;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Vuelve a comprobar quien es el dueno de la cuenta, en medio de una sesion ya
 * abierta.
 *
 * Un token de acceso valido dice que alguien entro con esa cuenta, no que sea
 * su dueno ahora mismo. Para lo que no se puede deshacer —eliminar la cuenta—
 * eso no alcanza, igual que no alcanza para cambiar la contrasena: si bastara,
 * robar un token equivaldria a quedarse con la cuenta. Aqui vive esa segunda
 * comprobacion, en un solo sitio, para que la verificacion en dos pasos la
 * pueda reutilizar cuando llegue.
 *
 * Cada cuenta prueba con lo que tiene: contrasena si la tiene, y si no, el ID
 * token de Google, que debe pertenecer a la misma cuenta de Google enlazada.
 * Sin esa comparacion, cualquier ID token de Google valido serviria para
 * confirmar la cuenta de otra persona.
 */
@Service
public class ReauthenticationService {

    /** Probar contrasenas aqui es tan atractivo como en el login, y la sesion ya esta abierta. */
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration ATTEMPTS_WINDOW = Duration.ofMinutes(15);

    private final PasswordEncoder passwordEncoder;
    private final GoogleTokenVerifier googleVerifier;
    private final RateLimiter rateLimiter;
    private final TwoFactorCodes twoFactor;

    public ReauthenticationService(PasswordEncoder passwordEncoder, GoogleTokenVerifier googleVerifier,
                                   RateLimiter rateLimiter, TwoFactorCodes twoFactor) {
        this.passwordEncoder = passwordEncoder;
        this.googleVerifier = googleVerifier;
        this.rateLimiter = rateLimiter;
        this.twoFactor = twoFactor;
    }

    /**
     * Comprueba la prueba que trae la peticion para la accion indicada.
     *
     * @param action            para que es, en palabras del usuario ("eliminar tu cuenta")
     * @param password          la contrasena presentada, o null
     * @param googleCredential  el ID token de Google presentado, o null
     * @throws InvalidRequestException  si no vino la prueba que esta cuenta necesita (400)
     * @throws UnauthenticatedException si vino pero no es correcta (401)
     */
    public void confirm(User user, String action, String password, String googleCredential) {
        confirm(user, action, password, googleCredential, null);
    }

    /**
     * Igual, y si la cuenta tiene verificacion en dos pasos, tambien el codigo de la
     * app (o uno de recuperacion): con la contrasena robada sola no alcanza.
     *
     * @param twoFactorCode el codigo presentado, o null
     */
    public void confirm(User user, String action, String password, String googleCredential, String twoFactorCode) {
        rateLimiter.check("reauth:" + user.getId(), MAX_ATTEMPTS, ATTEMPTS_WINDOW,
                "Demasiados intentos. Espera unos minutos y vuelve a intentarlo.");
        if (user.getPasswordHash() != null) {
            confirmWithPassword(user, action, password);
        } else {
            confirmWithGoogle(user, action, googleCredential);
        }
        requireSecondFactor(user, action, twoFactorCode);
    }

    /** Si la cuenta tiene verificacion en dos pasos, el codigo; si no, nada. */
    public void requireSecondFactor(User user, String action, String twoFactorCode) {
        if (!twoFactor.enabled(user)) {
            return;
        }
        // Quien tiene la sesion prestada no tiene el celular: que no pueda probar codigos en serie.
        rateLimiter.check("2fa-code:" + user.getId(), MAX_ATTEMPTS, ATTEMPTS_WINDOW,
                "Demasiados intentos. Espera unos minutos y vuelve a intentarlo.");
        if (twoFactorCode == null || twoFactorCode.isBlank()) {
            throw new InvalidRequestException("Escribe el código de tu app autenticadora para " + action + ".");
        }
        if (!twoFactor.verify(user, twoFactorCode)) {
            throw new UnauthenticatedException("El código no es correcto o ya se usó.");
        }
    }

    private void confirmWithPassword(User user, String action, String password) {
        if (password == null || password.isBlank()) {
            throw new InvalidRequestException("Escribe tu contraseña para " + action + ".");
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new UnauthenticatedException("La contraseña no es correcta.");
        }
    }

    private void confirmWithGoogle(User user, String action, String googleCredential) {
        if (googleCredential == null || googleCredential.isBlank()) {
            throw new InvalidRequestException("Vuelve a entrar con Google para " + action + ".");
        }
        GoogleIdentity google = googleVerifier.verify(googleCredential);
        // El "sub" y no el correo: el correo de una cuenta de Google puede cambiar, el sub no.
        if (user.getGoogleSubject() == null || !user.getGoogleSubject().equals(google.subject())) {
            throw new UnauthenticatedException("Esa cuenta de Google no es la de este usuario.");
        }
    }

}
