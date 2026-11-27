package com.checkout.backend.ai.assistant;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Tool;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Los bloques sin grafico que Claude puede poner en una respuesta: cifras,
 * tabla, ranking, comparacion, linea de tiempo, destacado y plan.
 *
 * Todo lo que llega se valida y recorta antes de ir al front: Claude puede
 * equivocarse de formato, y un bloque roto no debe romper la pantalla. Los
 * mensajes de error le dicen que corregir.
 */
@Component
public class BlockTools {

    static final Set<String> UNITS = Set.of("PEN", "USD", "PERCENT", "TOKENS", "COUNT");
    static final List<String> UNIT_LIST = List.of("PEN", "USD", "PERCENT", "TOKENS", "COUNT");
    private static final int MAX_TEXT = 400;
    private static final int MAX_LABEL = 60;

    static final String USAGE = "Muestra el bloque y devuelve su id. Escribe [[id]] en tu respuesta final donde debe "
            + "aparecer. Usalo solo si explica mejor que el texto.";

    List<Tool> definitions() {
        return List.of(
                tool("show_metrics", "Cifras protagonistas (1 a 4), con su variacion si la hay. Para cuando la respuesta "
                                + "es un par de numeros importantes, como lo gastado este mes contra el anterior. " + USAGE,
                        obj("items", array(obj("type", "object", "properties", obj(
                                        "label", str("Que es la cifra, corto"),
                                        "value", num("El valor"),
                                        "unit", unit(),
                                        "delta", num("Variacion como fraccion: -0.26 es -26 %. Opcional"),
                                        "deltaLabel", str("Contra que se compara, como 'vs octubre'. Opcional"),
                                        "higherIsGood", obj("type", "boolean", "description",
                                                "true si subir es bueno (ahorro, ingresos); false si es malo (gastos)")),
                                "required", List.of("label", "value", "unit")), "1 a 4 cifras")),
                        List.of("items")),
                tool("show_table", "Una tabla corta de registros concretos (hasta 20 filas y 6 columnas), como los "
                                + "gastos mas grandes o tus posiciones. Nunca para una sola fila. " + USAGE,
                        obj("columns", array(obj("type", "object", "properties", obj(
                                        "key", str("La clave del dato en cada fila"),
                                        "label", str("El titulo de la columna"),
                                        "unit", obj("type", "string", "enum", UNIT_LIST, "description",
                                                "Si la columna es un monto o porcentaje. Opcional")),
                                "required", List.of("key", "label")), "1 a 6 columnas"),
                                "rows", array(obj("type", "object", "description",
                                        "Una fila: un objeto con las claves de las columnas"), "Hasta 20 filas"),
                                "caption", str("Nota corta debajo de la tabla. Opcional")),
                        List.of("columns", "rows")),
                tool("show_ranking", "Un top N (hasta 10) ordenado de mayor a menor, cada uno con su barra, como las "
                                + "categorias o comercios donde mas gasta. " + USAGE,
                        obj("items", array(obj("type", "object", "properties", obj(
                                        "label", str("El nombre"),
                                        "value", num("El valor"),
                                        "detail", str("Un dato extra corto, como '12 compras'. Opcional")),
                                "required", List.of("label", "value")), "2 a 10 elementos"),
                                "unit", unit()),
                        List.of("items", "unit")),
                tool("show_comparison", "Dos cosas lado a lado (meses, activos, escenarios) con sus cifras y, si se "
                                + "puede, un veredicto. " + USAGE,
                        obj("left", side(), "right", side(),
                                "verdict", str("La conclusion en una frase. Opcional")),
                        List.of("left", "right")),
                tool("show_timeline", "Eventos en orden de fecha (hasta 12), como tus ordenes o los hitos de una meta. "
                                + USAGE,
                        obj("items", array(obj("type", "object", "properties", obj(
                                        "date", str("YYYY-MM-DD"),
                                        "title", str("Que paso"),
                                        "detail", str("Un detalle corto. Opcional"),
                                        "tone", obj("type", "string", "enum", List.of("gain", "loss", "neutral"))),
                                "required", List.of("date", "title")), "2 a 12 eventos")),
                        List.of("items")),
                tool("show_callout", "Un destacado: un consejo, una alerta o un dato importante, en una o dos frases. "
                                + USAGE,
                        obj("tone", obj("type", "string", "enum", List.of("tip", "warning", "info", "success")),
                                "text", str("El mensaje, en una o dos frases")),
                        List.of("tone", "text")),
                tool("show_steps", "Un plan en pasos (2 a 6), para cuando la persona pide como lograr algo. " + USAGE,
                        obj("items", array(obj("type", "object", "properties", obj(
                                        "title", str("El paso, en una frase"),
                                        "detail", str("Como o por que, corto. Opcional")),
                                "required", List.of("title")), "2 a 6 pasos")),
                        List.of("items")));
    }

    boolean handles(String name) {
        return name.startsWith("show_") && !name.equals("show_plot");
    }

    /** Valida el bloque, lo guarda y devuelve su id para que Claude lo ubique con [[id]]. */
    Map<String, Object> run(String name, Map<String, Object> input, AnswerBlocks blocks) {
        Map<String, Object> payload = switch (name) {
            case "show_metrics" -> metrics(input);
            case "show_table" -> table(input);
            case "show_ranking" -> ranking(input);
            case "show_comparison" -> comparison(input);
            case "show_timeline" -> timeline(input);
            case "show_callout" -> callout(input);
            case "show_steps" -> steps(input);
            default -> throw new IllegalArgumentException("No existe la herramienta " + name + ".");
        };
        String kind = name.substring("show_".length());
        return Map.of("id", blocks.add(kind, payload));
    }

    private Map<String, Object> metrics(Map<String, Object> input) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : objects(input, "items", 4)) {
            Map<String, Object> metric = new LinkedHashMap<>();
            metric.put("label", text(item, "label", MAX_LABEL, true));
            metric.put("value", number(item, "value", true));
            metric.put("unit", unitOf(item, true));
            putIfPresent(metric, "delta", number(item, "delta", false));
            putIfPresent(metric, "deltaLabel", text(item, "deltaLabel", MAX_LABEL, false));
            putIfPresent(metric, "higherIsGood", item.get("higherIsGood") instanceof Boolean b ? b : null);
            items.add(metric);
        }
        require(!items.isEmpty(), "show_metrics necesita al menos una cifra en 'items'.");
        return Map.of("items", items);
    }

    private Map<String, Object> table(Map<String, Object> input) {
        List<Map<String, Object>> columns = new ArrayList<>();
        for (Map<String, Object> column : objects(input, "columns", 6)) {
            Map<String, Object> clean = new LinkedHashMap<>();
            clean.put("key", text(column, "key", MAX_LABEL, true));
            clean.put("label", text(column, "label", MAX_LABEL, true));
            putIfPresent(clean, "unit", unitOf(column, false));
            columns.add(clean);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> row : objects(input, "rows", 20)) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (Map<String, Object> column : columns) {
                Object value = row.get((String) column.get("key"));
                clean.put((String) column.get("key"), value instanceof Number n ? n.doubleValue()
                        : value == null ? null : truncate(String.valueOf(value), 120));
            }
            rows.add(clean);
        }
        require(!columns.isEmpty(), "show_table necesita columnas.");
        require(rows.size() >= 2, "Una tabla de una fila se explica mejor con texto o con show_metrics.");
        Map<String, Object> table = new LinkedHashMap<>();
        table.put("columns", columns);
        table.put("rows", rows);
        putIfPresent(table, "caption", text(input, "caption", MAX_TEXT, false));
        return table;
    }

    private Map<String, Object> ranking(Map<String, Object> input) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : objects(input, "items", 10)) {
            Map<String, Object> clean = new LinkedHashMap<>();
            clean.put("label", text(item, "label", MAX_LABEL, true));
            clean.put("value", number(item, "value", true));
            putIfPresent(clean, "detail", text(item, "detail", MAX_LABEL, false));
            items.add(clean);
        }
        require(items.size() >= 2, "Un ranking necesita al menos 2 elementos.");
        items.sort((a, b) -> Double.compare((Double) b.get("value"), (Double) a.get("value")));
        return Map.of("items", items, "unit", unitOf(input, true));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> comparison(Map<String, Object> input) {
        Map<String, Object> clean = new LinkedHashMap<>();
        for (String key : List.of("left", "right")) {
            require(input.get(key) instanceof Map, "show_comparison necesita '" + key + "' con title e items.");
            Map<String, Object> side = (Map<String, Object>) input.get(key);
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map<String, Object> item : objects(side, "items", 5)) {
                items.add(Map.of("label", text(item, "label", MAX_LABEL, true), "value", number(item, "value", true),
                        "unit", unitOf(item, true)));
            }
            require(!items.isEmpty(), "Cada lado de show_comparison necesita al menos una cifra.");
            clean.put(key, Map.of("title", text(side, "title", MAX_LABEL, true), "items", items));
        }
        putIfPresent(clean, "verdict", text(input, "verdict", MAX_TEXT, false));
        return clean;
    }

    private Map<String, Object> timeline(Map<String, Object> input) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : objects(input, "items", 12)) {
            String date = text(item, "date", 10, true);
            try {
                LocalDate.parse(date);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("Las fechas de show_timeline van como YYYY-MM-DD.");
            }
            Map<String, Object> clean = new LinkedHashMap<>();
            clean.put("date", date);
            clean.put("title", text(item, "title", MAX_LABEL * 2, true));
            putIfPresent(clean, "detail", text(item, "detail", MAX_TEXT, false));
            String tone = text(item, "tone", 10, false);
            clean.put("tone", tone != null && Set.of("gain", "loss").contains(tone) ? tone : "neutral");
            items.add(clean);
        }
        require(items.size() >= 2, "Una linea de tiempo necesita al menos 2 eventos.");
        items.sort((a, b) -> ((String) a.get("date")).compareTo((String) b.get("date")));
        return Map.of("items", items);
    }

    private Map<String, Object> callout(Map<String, Object> input) {
        String tone = text(input, "tone", 10, true);
        require(Set.of("tip", "warning", "info", "success").contains(tone), "tone tiene que ser tip, warning, info o success.");
        return Map.of("tone", tone, "markdown", text(input, "text", MAX_TEXT, true));
    }

    private Map<String, Object> steps(Map<String, Object> input) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> item : objects(input, "items", 6)) {
            Map<String, Object> clean = new LinkedHashMap<>();
            clean.put("title", text(item, "title", MAX_LABEL * 2, true));
            putIfPresent(clean, "detail", text(item, "detail", MAX_TEXT, false));
            items.add(clean);
        }
        require(items.size() >= 2, "Un plan necesita al menos 2 pasos.");
        return Map.of("items", items);
    }

    // ---------- ayudas

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> objects(Map<String, Object> input, String key, int max) {
        if (!(input.get(key) instanceof List<?> list)) {
            throw new IllegalArgumentException("Falta la lista '" + key + "'.");
        }
        return list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).limit(max).toList();
    }

    private static String text(Map<String, Object> input, String key, int max, boolean required) {
        Object value = input.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            if (required) {
                throw new IllegalArgumentException("Falta '" + key + "'.");
            }
            return null;
        }
        return truncate(String.valueOf(value).strip(), max);
    }

    private static Double number(Map<String, Object> input, String key, boolean required) {
        if (input.get(key) instanceof Number number && Double.isFinite(number.doubleValue())) {
            return number.doubleValue();
        }
        if (required) {
            throw new IllegalArgumentException("'" + key + "' tiene que ser un numero.");
        }
        return null;
    }

    private static String unitOf(Map<String, Object> input, boolean required) {
        String unit = text(input, "unit", 10, required);
        if (unit == null) {
            return null;
        }
        require(UNITS.contains(unit), "unit tiene que ser uno de " + UNIT_LIST + ".");
        return unit;
    }

    private static void putIfPresent(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static String truncate(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static Tool tool(String name, String description, Map<String, Object> properties, List<String> required) {
        Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
        properties.forEach((key, schema) -> props.putAdditionalProperty(key, JsonValue.from(schema)));
        return Tool.builder().name(name).description(description)
                .inputSchema(Tool.InputSchema.builder().properties(props.build()).required(required).build()).build();
    }

    private static Map<String, Object> side() {
        return obj("type", "object", "properties", obj(
                        "title", str("Que es este lado, como 'Octubre' o 'AAPL'"),
                        "items", array(obj("type", "object", "properties", obj(
                                "label", str("La cifra"), "value", num("El valor"), "unit", unit()),
                                "required", List.of("label", "value", "unit")), "1 a 5 cifras")),
                "required", List.of("title", "items"));
    }

    private static Map<String, Object> unit() {
        return obj("type", "string", "enum", UNIT_LIST, "description",
                "PEN soles, USD dolares, PERCENT porcentaje, TOKENS fichas, COUNT cantidad");
    }

    private static Map<String, Object> str(String description) {
        return obj("type", "string", "description", description);
    }

    private static Map<String, Object> num(String description) {
        return obj("type", "number", "description", description);
    }

    private static Map<String, Object> array(Map<String, Object> items, String description) {
        return obj("type", "array", "items", items, "description", description);
    }

    /** Claves en el orden en que se escriben: el esquema no cambia entre reinicios y el prompt se cachea. */
    private static Map<String, Object> obj(Object... keysAndValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }

}
