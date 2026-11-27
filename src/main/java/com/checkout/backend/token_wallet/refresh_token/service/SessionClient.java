package com.checkout.backend.token_wallet.refresh_token.service;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Desde donde llega la peticion que abre o renueva una sesion: dispositivo, IP y
 * lugar aproximado. Es lo que permite que la persona reconozca sus sesiones y note
 * una que no es suya ("Chrome en Windows, San Juan de Lurigancho").
 *
 * El lugar sale de las cabeceras que Vercel agrega al reenviar la peticion: ciudad
 * (en Lima suele ser el distrito), region y pais, calculados de la IP. Asi la IP no
 * se manda a ningun servicio mas. Es aproximado (con datos moviles puede salir donde
 * esta la antena), y quien llame directo al balanceador podria inventar esas
 * cabeceras: es un dato para orientarse, no una prueba.
 *
 * Fuera de una peticion (pruebas, tareas) devuelve todo vacio.
 */
@Component
public class SessionClient {

    /** Lo que se sabe del cliente; cualquier campo puede ser null. */
    public record Info(String device, String ip, String location) {
        static final Info UNKNOWN = new Info(null, null, null);
    }

    /** ISO 3166-2:PE: lo que manda Vercel como region, con el nombre que se lee. */
    private static final Map<String, String> PERU_REGIONS = Map.ofEntries(
            Map.entry("AMA", "Amazonas"), Map.entry("ANC", "Áncash"), Map.entry("APU", "Apurímac"),
            Map.entry("ARE", "Arequipa"), Map.entry("AYA", "Ayacucho"), Map.entry("CAJ", "Cajamarca"),
            Map.entry("CAL", "Callao"), Map.entry("CUS", "Cusco"), Map.entry("HUV", "Huancavelica"),
            Map.entry("HUC", "Huánuco"), Map.entry("ICA", "Ica"), Map.entry("JUN", "Junín"),
            Map.entry("LAL", "La Libertad"), Map.entry("LAM", "Lambayeque"), Map.entry("LIM", "Lima"),
            Map.entry("LMA", "Lima"), Map.entry("LOR", "Loreto"), Map.entry("MDD", "Madre de Dios"),
            Map.entry("MOQ", "Moquegua"), Map.entry("PAS", "Pasco"), Map.entry("PIU", "Piura"),
            Map.entry("PUN", "Puno"), Map.entry("SAM", "San Martín"), Map.entry("TAC", "Tacna"),
            Map.entry("TUM", "Tumbes"), Map.entry("UCA", "Ucayali"));

    public Info current() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return Info.UNKNOWN;
        }
        HttpServletRequest request = attributes.getRequest();
        return new Info(device(request.getHeader("X-Cashout-Client"), request.getHeader("User-Agent")),
                request.getRemoteAddr(),
                location(request.getHeader("x-vercel-ip-city"), request.getHeader("x-vercel-ip-country-region"),
                        request.getHeader("x-vercel-ip-country")));
    }

    /**
     * "Chrome en Windows" a partir del User-Agent, o "App Cash-Out en Android (Pixel 7)"
     * si la app se presenta con X-Cashout-Client ("android; Pixel 7").
     */
    static String device(String appClient, String userAgent) {
        if (appClient != null && !appClient.isBlank()) {
            String[] parts = appClient.split(";", 2);
            String os = switch (parts[0].strip().toLowerCase(Locale.ROOT)) {
                case "ios" -> "iPhone";
                case "android" -> "Android";
                default -> "el celular";
            };
            String model = parts.length > 1 ? parts[1].strip() : "";
            return clip("App Cash-Out en " + os + (model.isEmpty() ? "" : " (" + model + ")"));
        }
        if (userAgent == null || userAgent.isBlank()) {
            return null;
        }
        String ua = userAgent;
        String browser = ua.contains("Edg/") ? "Edge"
                : ua.contains("OPR/") || ua.contains("Opera") ? "Opera"
                : ua.contains("SamsungBrowser") ? "Samsung Internet"
                : ua.contains("Firefox/") || ua.contains("FxiOS") ? "Firefox"
                : ua.contains("Chrome/") || ua.contains("CriOS") ? "Chrome"
                : ua.contains("Safari/") ? "Safari"
                : ua.startsWith("okhttp") ? "App Cash-Out"
                : "Navegador";
        String os = ua.contains("Windows") ? "Windows"
                : ua.contains("Android") ? "Android"
                : ua.contains("iPhone") ? "iPhone"
                : ua.contains("iPad") ? "iPad"
                : ua.contains("CrOS") ? "ChromeOS"
                : ua.contains("Mac OS X") || ua.contains("Macintosh") ? "Mac"
                : ua.contains("Linux") ? "Linux"
                : null;
        return clip(os == null ? browser : browser + " en " + os);
    }

    /** "Miraflores, Lima" en Peru; "Santiago, Chile" fuera. Null si Vercel no dijo nada. */
    static String location(String rawCity, String region, String country) {
        String city = decode(rawCity);
        String countryCode = country == null ? "" : country.strip().toUpperCase(Locale.ROOT);
        String countryName = countryCode.isEmpty() ? null
                : Locale.of("", countryCode).getDisplayCountry(Locale.of("es", "PE"));
        if ("PE".equals(countryCode)) {
            String regionName = region == null ? null : PERU_REGIONS.get(region.strip().toUpperCase(Locale.ROOT));
            if (city != null && regionName != null && !city.equalsIgnoreCase(regionName)) {
                return clip(city + ", " + regionName);
            }
            if (city != null) {
                return clip(city + ", Perú");
            }
            return regionName != null ? clip(regionName + ", Perú") : "Perú";
        }
        if (city != null && countryName != null) {
            return clip(city + ", " + countryName);
        }
        return countryName != null && !countryName.isBlank() ? clip(countryName) : city;
    }

    /** "190.235.•.•": lo justo para reconocer la red sin exponer la IP entera. */
    public static String maskIp(String ip) {
        if (ip == null || ip.isBlank()) {
            return null;
        }
        if (ip.contains(":")) {
            String[] groups = ip.split(":");
            return groups.length >= 2 ? groups[0] + ":" + groups[1] + ":…" : ip;
        }
        String[] parts = ip.split("\\.");
        return parts.length == 4 ? parts[0] + "." + parts[1] + ".•.•" : ip;
    }

    /** Vercel manda la ciudad codificada para URL ("San%20Isidro"). */
    private static String decode(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String decoded = URLDecoder.decode(value, StandardCharsets.UTF_8).strip();
            return decoded.isEmpty() ? null : decoded;
        } catch (IllegalArgumentException e) {
            return value.strip();
        }
    }

    private static String clip(String text) {
        return text.length() > 120 ? text.substring(0, 120) : text;
    }

}
