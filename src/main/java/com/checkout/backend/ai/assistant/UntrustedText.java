package com.checkout.backend.ai.assistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Lo que el asistente lee de terceros, y lo que contesta, pasado por un filtro.
 *
 * Por dos lados puede entrar texto que intente darle ordenes al modelo: las
 * descripciones de los movimientos (las escribe la persona, o llegan de un
 * correo del banco o de WhatsApp) y las noticias del mercado. El prompt ya dice
 * que eso son datos; esto achica lo que un texto asi puede conseguir:
 *
 * - a la entrada, se quitan los enlaces y los correos (lo que un ataque usaria
 *   para mandar a la persona a otro sitio) y los caracteres de control, y se
 *   recorta el largo;
 * - a la salida, la respuesta no puede traer enlaces: el asistente no tiene
 *   ningun motivo legitimo para mandar a nadie a una pagina, asi que un enlace
 *   en la respuesta es casi seguro un texto ajeno que se colo.
 *
 * No intenta reconocer frases como "ignora tus instrucciones": eso no tiene fin
 * y da falsa seguridad. Lo que protege de verdad es que el asistente no puede
 * hacer nada (sus herramientas son de solo lectura y sobre el mismo usuario) y
 * que lo que diga no puede llevar a ningun lado.
 */
public final class UntrustedText {

    /** Enlaces con esquema, con www, o un dominio seguido de una ruta. Un dominio suelto (netflix.com) es informacion, no un enlace. */
    private static final Pattern LINK = Pattern.compile(
            "(?i)\\b(?:(?:https?|ftp)://|www\\.)\\S+|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)+/\\S*");
    private static final Pattern EMAIL = Pattern.compile("(?i)\\b[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}\\b");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n\\t]]");
    static final String LINK_REMOVED = "[enlace quitado]";

    private UntrustedText() {
    }

    /** Un texto de terceros listo para dárselo al modelo. */
    public static String clean(String text, int max) {
        if (text == null) {
            return null;
        }
        String clean = CONTROL.matcher(text).replaceAll("");
        clean = EMAIL.matcher(clean).replaceAll("[correo]");
        clean = LINK.matcher(clean).replaceAll("[enlace]");
        clean = clean.replaceAll("\\s+", " ").strip();
        return clean.length() > max ? clean.substring(0, max - 1) + "…" : clean;
    }

    /** La respuesta del modelo sin enlaces. */
    public static String scrub(String text) {
        return text == null ? null : LINK.matcher(text).replaceAll(LINK_REMOVED);
    }

    /** Lo mismo en cada texto de los bloques (titulos, celdas, consejos...). */
    @SuppressWarnings("unchecked")
    static Object scrubAll(Object value) {
        if (value instanceof String text) {
            return scrub(text);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            ((Map<String, Object>) map).forEach((key, item) -> copy.put(key, scrubAll(item)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(scrubAll(item)));
            return copy;
        }
        return value;
    }

}
