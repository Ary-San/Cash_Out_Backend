package com.checkout.backend.savings.exchange;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serie PD04640PD del BCRP: "Tipo de cambio - TC Sistema bancario SBS (S/ por US$) - Venta".
 * Responde {"periods":[{"name":"05.Nov.26","values":["3.452"]}, ...]}; un dia sin dato trae "n.d.".
 * El BCRP manda ese JSON anunciado como text/html: se lee como texto y se interpreta aqui.
 */
@Component
public class RestBcrpClient implements BcrpClient {

    private static final String URL = "https://estadisticas.bcrp.gob.pe/estadisticas/series/api/PD04640PD/json/{from}/{to}";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<Map<String, Object>> BODY = new TypeReference<>() {
    };
    /** El BCRP abrevia los meses en espanol (Ene, Abr, Ago, Set, Dic); se aceptan tambien en ingles. */
    private static final Map<String, Integer> MONTHS = Map.ofEntries(
            Map.entry("ene", 1), Map.entry("jan", 1), Map.entry("feb", 2), Map.entry("mar", 3), Map.entry("abr", 4),
            Map.entry("apr", 4), Map.entry("may", 5), Map.entry("jun", 6), Map.entry("jul", 7), Map.entry("ago", 8),
            Map.entry("aug", 8), Map.entry("set", 9), Map.entry("sep", 9), Map.entry("oct", 10), Map.entry("nov", 11),
            Map.entry("dic", 12), Map.entry("dec", 12));

    private final RestClient http;

    public RestBcrpClient() {
        Duration timeout = Duration.ofSeconds(8);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Map<LocalDate, BigDecimal> sellRates(LocalDate from, LocalDate to) {
        String body = http.get().uri(URL, from.toString(), to.toString()).retrieve().body(String.class);
        return parseText(body);
    }

    static Map<LocalDate, BigDecimal> parseText(String body) {
        return body == null || body.isBlank() ? Map.of() : parse(JSON.readValue(body, BODY));
    }

    static Map<LocalDate, BigDecimal> parse(Map<String, Object> body) {
        Map<LocalDate, BigDecimal> rates = new TreeMap<>();
        if (body == null || !(body.get("periods") instanceof List<?> periods)) {
            return rates;
        }
        for (Object p : periods) {
            if (!(p instanceof Map<?, ?> period) || !(period.get("values") instanceof List<?> values) || values.isEmpty()) {
                continue;
            }
            LocalDate date = date(String.valueOf(period.get("name")));
            String value = String.valueOf(values.get(0)).strip();
            if (date != null && value.matches("\\d+(\\.\\d+)?")) {
                rates.put(date, new BigDecimal(value));
            }
        }
        return rates;
    }

    /** "05.Nov.26" es el 5 de noviembre de 2026. */
    static LocalDate date(String name) {
        String[] parts = name.split("\\.");
        if (parts.length != 3) return null;
        Integer month = MONTHS.get(parts[1].toLowerCase(Locale.ROOT));
        try {
            return month == null ? null : LocalDate.of(2000 + Integer.parseInt(parts[2]), month, Integer.parseInt(parts[0]));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
