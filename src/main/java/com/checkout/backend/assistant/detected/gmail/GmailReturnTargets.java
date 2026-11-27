package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.exceptions.InvalidRequestException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * A donde puede volver el permiso de Gmail cuando se pide desde la app del celular.
 *
 * La web recibe el ticket en su propia direccion, que es fija. La app abre Google
 * en un navegador sin sesion, asi que el ticket tiene que volver a la app, que si
 * la tiene, para que lo confirme. Esa direccion de vuelta la manda la app, y por
 * eso se valida contra una lista cerrada: el ticket solo protege si llega a quien
 * pidio el permiso. Si cualquier direccion valiera, un atacante podria pedir el
 * permiso para su cuenta, apuntar la vuelta a un servidor suyo y mandarle el
 * enlace a otra persona: el ticket con el Gmail de ella le llegaria a el, y lo
 * confirmaria con su propia sesion.
 *
 * Lo que vale, y solo abre esta app:
 * - el esquema propio de la app (cashoutmobilefront://), para los builds;
 * - el proyecto de Cash-Out en los servidores de Expo (exp://u.expo.dev/{id}),
 *   que es como se abre en Expo Go. Ese servidor solo sirve el codigo publicado
 *   del proyecto, asi que nadie mas puede recibir el enlace;
 * - prefijos extra por configuracion, solo para probar en una red local.
 */
@Component
public class GmailReturnTargets {

    private final List<String> allowed;

    public GmailReturnTargets(@Value("${app.mobile.scheme:cashoutmobilefront}") String scheme,
                              @Value("${app.mobile.expo-project-id:5930c07c-ca42-46f2-bec7-68cec6413b5f}") String expoProjectId,
                              @Value("${app.mobile.extra-return-prefixes:}") String extra) {
        List<String> base = new java.util.ArrayList<>();
        if (!scheme.isBlank()) {
            base.add(scheme.strip().toLowerCase(Locale.ROOT) + "://");
        }
        if (!expoProjectId.isBlank()) {
            for (String expo : List.of("exp://u.expo.dev/", "exps://u.expo.dev/")) {
                base.add(expo + expoProjectId.strip().toLowerCase(Locale.ROOT));
            }
        }
        Arrays.stream(extra.split(",")).map(String::strip).filter(p -> !p.isEmpty())
                .map(p -> p.toLowerCase(Locale.ROOT)).forEach(base::add);
        this.allowed = List.copyOf(base);
    }

    /**
     * La direccion de vuelta si es de la app; null si no vino ninguna (la web).
     *
     * @throws InvalidRequestException si vino una que no abre esta app
     */
    public String validate(String returnTo) {
        if (returnTo == null || returnTo.isBlank()) {
            return null;
        }
        String candidate = returnTo.strip();
        String lower = candidate.toLowerCase(Locale.ROOT);
        boolean ok = candidate.length() <= 300 && allowed.stream().anyMatch(prefix -> lower.startsWith(prefix)
                // El id del proyecto tiene que terminar ahi: u.expo.dev/{id}-otro no es este proyecto.
                && (prefix.endsWith("://") || lower.length() == prefix.length()
                || "/?#".indexOf(lower.charAt(prefix.length())) >= 0));
        if (!ok) {
            throw new InvalidRequestException("Esa dirección de vuelta no es de la app de Cash-Out.");
        }
        return candidate;
    }

}
