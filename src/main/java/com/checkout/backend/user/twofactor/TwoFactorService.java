package com.checkout.backend.user.twofactor;

import com.checkout.backend.email.EmailDetails;
import com.checkout.backend.email.EmailService;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.UnauthenticatedException;
import com.checkout.backend.token_wallet.refresh_token.service.RefreshTokenService;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import com.checkout.backend.user.service.ReauthenticationService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Activar, desactivar y renovar la verificacion en dos pasos (TOTP).
 *
 * Lo que cuida, de la lista de la nota de seguridad:
 * - Activar pide volver a probar quien es (contrasena, o Google si no tiene) y
 *   un correo confirmado: una cuenta que alguien creo con un correo ajeno no puede
 *   blindarse contra su verdadero dueno.
 * - Se activa recien al confirmar el primer codigo: asi nadie queda fuera por un
 *   QR mal escaneado.
 * - Al activarla se cierran las demas sesiones: si no, una sesion robada seguiria
 *   renovandose sin pasar nunca por el codigo.
 * - Desactivarla pide la prueba de identidad y el codigo.
 * - Activar y desactivar avisan por correo, por si no fue la persona.
 */
@Service
public class TwoFactorService {

    private static final Logger log = LoggerFactory.getLogger(TwoFactorService.class);
    private static final String ISSUER = "Cash-Out";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final TwoFactorCodes codes;
    private final TotpKeyCipher cipher;
    private final ReauthenticationService reauthentication;
    private final RefreshTokenService refreshTokens;
    private final EmailService email;
    private final com.checkout.backend.notification.center.NotificationService notifications;
    private final Clock clock;

    public TwoFactorService(UserRepository users, TwoFactorCodes codes, TotpKeyCipher cipher,
                            ReauthenticationService reauthentication, RefreshTokenService refreshTokens,
                            EmailService email, com.checkout.backend.notification.center.NotificationService notifications,
                            Clock clock) {
        this.notifications = notifications;
        this.users = users;
        this.codes = codes;
        this.cipher = cipher;
        this.reauthentication = reauthentication;
        this.refreshTokens = refreshTokens;
        this.email = email;
        this.clock = clock;
    }

    /**
     * @param available false si el servidor no tiene TOTP_KEY
     * @param pending   se genero el secreto pero falta confirmar el primer codigo
     */
    public record Status(boolean available, boolean enabled, boolean pending, int recoveryCodesLeft) {
    }

    /** Lo que se muestra para agregar la cuenta a la app: el QR sale de otpauthUri. */
    public record Setup(String secret, String otpauthUri) {
    }

    @Transactional(readOnly = true)
    public Status status(User user) {
        boolean enabled = codes.enabled(user);
        return new Status(cipher.available(), enabled, !enabled && user.getTotpSecret() != null,
                enabled ? codes.recoveryCodesLeft(user) : 0);
    }

    /** Paso 1: genera el secreto (sin activarlo todavia) y devuelve como agregarlo a la app. */
    @Transactional
    public Setup setup(User user, String password, String googleCredential) {
        if (!cipher.available()) {
            throw new InvalidRequestException("La verificación en dos pasos no está disponible en este servidor.");
        }
        if (codes.enabled(user)) {
            throw new InvalidRequestException("La verificación en dos pasos ya está activa.");
        }
        if (!user.isEmailVerified()) {
            throw new InvalidRequestException("Confirma tu correo antes de activar la verificación en dos pasos.");
        }
        reauthentication.confirm(user, "activar la verificación en dos pasos", password, googleCredential);
        byte[] secret = Totp.newSecret(RANDOM);
        user.setTotpSecret(cipher.encrypt(secret));
        user.setTotpEnabledAt(null);
        user.setTotpLastStep(null);
        users.save(user);
        String base32 = Totp.base32(secret);
        String label = URLEncoder.encode(ISSUER + ":" + user.getEmail(), StandardCharsets.UTF_8).replace("+", "%20");
        String uri = "otpauth://totp/" + label + "?secret=" + base32 + "&issuer=" + ISSUER
                + "&algorithm=SHA1&digits=" + Totp.DIGITS + "&period=" + Totp.PERIOD_SECONDS;
        return new Setup(base32.replaceAll("(.{4})(?!$)", "$1 "), uri);
    }

    /**
     * Paso 2: el primer codigo de la app confirma que quedo bien agregada. Se activa,
     * se cierran las demas sesiones y se devuelven los codigos de recuperacion, que
     * se muestran una sola vez.
     */
    @Transactional
    public List<String> enable(User user, String code) {
        if (codes.enabled(user)) {
            throw new InvalidRequestException("La verificación en dos pasos ya está activa.");
        }
        if (user.getTotpSecret() == null) {
            throw new InvalidRequestException("Primero genera el código QR.");
        }
        if (code == null || !codes.acceptTotp(user, code.replaceAll("\\s", ""))) {
            throw new UnauthenticatedException("El código no es correcto. Revisa que la hora del celular esté al día.");
        }
        user.setTotpEnabledAt(LocalDateTime.now(clock));
        users.save(user);
        List<String> recovery = codes.newRecoveryCodes(user);
        refreshTokens.revokeAll(user);
        notify(user, "Activaste la verificación en dos pasos", """
                Hola %s:

                Activaste la verificación en dos pasos en Cash-Out. Desde ahora, al entrar te pediremos el código de tu \
                app autenticadora. Cerramos tus demás sesiones abiertas.

                Si no fuiste tú, cambia tu contraseña enseguida.""".formatted(user.getName()));
        return recovery;
    }

    /** Apagarla pide lo mismo que eliminar la cuenta: la prueba de identidad y el codigo. */
    @Transactional
    public void disable(User user, String password, String googleCredential, String code) {
        if (!codes.enabled(user)) {
            throw new InvalidRequestException("La verificación en dos pasos no está activa.");
        }
        reauthentication.confirm(user, "desactivar la verificación en dos pasos", password, googleCredential, code);
        codes.clear(user);
        notify(user, "Desactivaste la verificación en dos pasos", """
                Hola %s:

                Desactivaste la verificación en dos pasos en Cash-Out. Para entrar ya no te pediremos el código.

                Si no fuiste tú, cambia tu contraseña y vuelve a activarla.""".formatted(user.getName()));
    }

    /** Diez codigos nuevos (los anteriores dejan de servir), con un codigo de la app. */
    @Transactional
    public List<String> regenerateRecoveryCodes(User user, String code) {
        if (!codes.enabled(user)) {
            throw new InvalidRequestException("La verificación en dos pasos no está activa.");
        }
        reauthentication.requireSecondFactor(user, "generar códigos nuevos", code);
        return codes.newRecoveryCodes(user);
    }

    private void notify(User user, String subject, String body) {
        try {
            notifications.notify(user.getId(), com.checkout.backend.notification.center.Notification.Type.SECURITY, subject,
                    subject.startsWith("Activaste") ? "Desde ahora te pedimos el código de tu app al entrar."
                            : "Para entrar ya no te pedimos el código. Si no fuiste tú, cambia tu contraseña.",
                    "/perfil#perfil-2fa", null);
        } catch (RuntimeException e) {
            log.warn("No se pudo dejar el aviso de 2FA del usuario {}: {}", user.getId(), e.getMessage());
        }
        try {
            email.send(new EmailDetails(user.getEmail(), subject, body));
        } catch (RuntimeException e) {
            // El aviso es una cortesia: si el correo falla, el cambio igual queda hecho.
            log.warn("No se pudo avisar al usuario {} del cambio de 2FA: {}", user.getId(), e.getMessage());
        }
    }

}
