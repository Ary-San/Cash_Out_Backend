package com.checkout.backend.user.service;

import com.checkout.backend.email.EmailDetails;
import com.checkout.backend.email.EmailService;
import com.checkout.backend.user.model.User;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * El aviso de un inicio de sesion desde un dispositivo o un lugar que la persona no
 * uso en los ultimos 90 dias.
 *
 * Es la alarma de verdad contra un intruso: nadie revisa la lista de sesiones todos
 * los dias, pero un correo que dice "Chrome en Windows, cerca de San Juan de
 * Lurigancho" cuando uno nunca estuvo ahi se nota enseguida. Dice como cerrar esa
 * sesion y que hacer despues.
 */
@Component
public class LoginAlerts {

    private static final Logger log = LoggerFactory.getLogger(LoginAlerts.class);
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d 'de' MMMM, h:mm a", Locale.of("es", "PE"));

    private final EmailService email;
    private final com.checkout.backend.notification.center.NotificationService notifications;
    private final Clock clock;
    private final String frontendUrl;

    public LoginAlerts(EmailService email, com.checkout.backend.notification.center.NotificationService notifications,
                       Clock clock, @Value("${app.frontend-url}") String frontendUrl) {
        this.email = email;
        this.notifications = notifications;
        this.clock = clock;
        this.frontendUrl = frontendUrl.endsWith("/") ? frontendUrl.substring(0, frontendUrl.length() - 1) : frontendUrl;
    }

    public void newSignIn(User user, String device, String location) {
        try {
            notifications.notify(user.getId(), com.checkout.backend.notification.center.Notification.Type.SECURITY,
                    "Nuevo inicio de sesión", "%s, cerca de %s. ¿No fuiste tú? Cierra esa sesión en Perfil y cambia tu contraseña."
                            .formatted(device, location), "/perfil#perfil-sesiones", null);
        } catch (RuntimeException e) {
            // Un aviso que falla no puede impedir entrar.
            log.warn("No se pudo dejar el aviso de inicio nuevo del usuario {}: {}", user.getId(), e.getMessage());
        }
        try {
            email.send(new EmailDetails(user.getEmail(), "Nuevo inicio de sesión en Cash-Out", """
                    Hola %s:

                    Alguien entró a tu cuenta de Cash-Out desde un dispositivo o lugar nuevo:

                      Dispositivo: %s
                      Lugar aproximado: %s
                      Fecha: %s

                    Si fuiste tú, no tienes que hacer nada.

                    Si no fuiste tú, entra a %s/perfil, cierra esa sesión en «Sesiones activas» y cambia tu \
                    contraseña. Para que no vuelva a pasar, activa la verificación en dos pasos.

                    El lugar sale de la conexión a internet y es aproximado: con datos móviles puede mostrar un \
                    distrito cercano.""".formatted(user.getName(), device, location,
                    LocalDateTime.now(clock).format(WHEN), frontendUrl)));
        } catch (RuntimeException e) {
            // El aviso es una cortesia: si el correo falla, el inicio de sesion sigue.
            log.warn("No se pudo avisar del inicio de sesion nuevo al usuario {}: {}", user.getId(), e.getMessage());
        }
    }

}
