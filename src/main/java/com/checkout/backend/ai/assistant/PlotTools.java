package com.checkout.backend.ai.assistant;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.Tool;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * show_plot: el grafico armado con la gramatica de Cash-Out (datos en linea,
 * capas, marcas y canales). Los fronts lo dibujan animado e interactivo.
 *
 * Aqui se valida todo antes de mandarlo: que las marcas y claves existan, que
 * los campos usados esten en los datos con el tipo correcto, que las
 * expresiones de color se entiendan, y los limites. Los datos van siempre en
 * linea: el grafico nunca va a buscar nada.
 */
@Component
public class PlotTools {

    static final Set<String> MARKS = Set.of("bar", "line", "area", "point", "rule", "rect", "arc", "text");
    static final Set<String> FIELD_TYPES = Set.of("quantitative", "category", "date");
    /** En orden fijo: va en el esquema y el esquema se cachea. */
    static final List<String> TOKEN_LIST = List.of("series-1", "series-2", "series-3", "series-4", "series-5", "series-6",
            "series-7", "gain", "loss", "income", "expense", "accent", "muted");
    static final Set<String> COLOR_TOKENS = Set.copyOf(TOKEN_LIST);
    static final int MAX_ROWS = 400;
    static final int MAX_FIELDS = 12;
    static final int MAX_LAYERS = 4;
    static final int MAX_SERIES = 7;
    static final int MAX_ANNOTATIONS = 6;

    /**
     * La gramatica entera de las expresiones: campo, comparador y un numero, otro
     * campo o un texto entre comillas simples. Nada mas: nunca se ejecutan como codigo.
     */
    static final Pattern EXPRESSION = Pattern.compile(
            "^\\s*([\\p{L}_][\\p{L}\\p{N}_]*)\\s*(>=|<=|==|!=|>|<)\\s*(-?\\d+(?:\\.\\d+)?|[\\p{L}_][\\p{L}\\p{N}_]*|'[^']{0,40}')\\s*$");

    Tool definition() {
        Map<String, Object> channel = obj("type", "object", "properties", obj(
                        "field", str("El campo de data"),
                        "type", obj("type", "string", "enum", List.of("quantitative", "category", "date"),
                                "description", "quantitative: numero; category: texto; date: YYYY-MM-DD"),
                        "title", str("Como se llama en el tooltip y la leyenda. Opcional")),
                "required", List.of("field", "type"));
        Map<String, Object> fieldOnly = obj("type", "object", "properties", obj("field", str("El campo de data")),
                "required", List.of("field"));
        Map<String, Object> token = obj("type", "string", "enum", TOKEN_LIST);
        Map<String, Object> axis = obj("type", "object", "properties", obj(
                "title", str("Opcional"),
                "unit", obj("type", "string", "enum", BlockTools.UNIT_LIST),
                "zero", obj("type", "boolean", "description", "Si el eje empieza en 0 (por defecto si, en barras y areas)")));
        Map<String, Object> properties = obj(
                "title", str("Titulo corto"),
                "description", str("Obligatoria: la conclusion del grafico en una frase (la lee el lector de pantalla)"),
                "data", obj("type", "array", "description", "Las filas, en linea (hasta " + MAX_ROWS + " y "
                        + MAX_FIELDS + " campos). Numeros, textos o fechas YYYY-MM-DD. Los nombres de los campos se ven "
                        + "en el tooltip: que se lean bien (apertura, cierre, invertido)", "items", obj("type", "object")),
                "layers", obj("type", "array", "description", "1 a " + MAX_LAYERS + " capas, una encima de otra",
                        "items", obj("type", "object", "properties", obj(
                                        "mark", obj("type", "string", "enum", List.of("bar", "line", "area", "point",
                                                "rule", "rect", "arc", "text")),
                                        "encoding", obj("type", "object", "properties", obj(
                                                "x", channel, "y", channel,
                                                "x2", obj("type", "object", "description",
                                                        "Extremo en x (barras flotantes o reglas horizontales)",
                                                        "properties", obj("field", str("Campo numerico"))),
                                                "y2", obj("type", "object", "description",
                                                        "Extremo en y: barras flotantes (cascada, velas: y=apertura, "
                                                                + "y2=cierre) o reglas (y=minimo, y2=maximo)",
                                                        "properties", obj("field", str("Campo numerico"))),
                                                "color", obj("type", "object", "description",
                                                        "{field}: un color por valor (una serie cada uno; en rect, un "
                                                                + "campo numerico da la intensidad). {value}: un token "
                                                                + "fijo (en rect, el tono). {when, then, else}: color "
                                                                + "por fila segun una comparacion simple, como "
                                                                + "\"c >= o\" o \"monto > 200\"",
                                                        "properties", obj("field", str("Campo"), "value", token,
                                                                "when", str("campo >=|<=|>|<|==|!= numero, campo o 'texto'"),
                                                                "then", token, "else", token)),
                                                "size", obj("type", "object", "description",
                                                        "Solo en point: un campo numerico para el tamano",
                                                        "properties", obj("field", str("Campo"))),
                                                "theta", obj("type", "object", "description",
                                                        "Solo en arc: el campo numerico de cada porcion",
                                                        "properties", obj("field", str("Campo"),
                                                                "unit", obj("type", "string", "enum",
                                                                        BlockTools.UNIT_LIST))),
                                                "text", obj("type", "object", "description",
                                                        "Solo en text: el campo que se escribe", "properties",
                                                        obj("field", str("Campo"))))),
                                        "curve", obj("type", "string", "enum", List.of("linear", "smooth"),
                                                "description", "En line y area"),
                                        "points", obj("type", "boolean", "description", "En line: marcar los puntos"),
                                        "stack", obj("type", "boolean", "description",
                                                "En bar y area con color por campo: apilar (por defecto si) o lado a lado")),
                                "required", List.of("mark", "encoding"))),
                "axes", obj("type", "object", "properties", obj("x", axis, "y", axis)),
                "annotations", obj("type", "array", "description", "Hasta " + MAX_ANNOTATIONS + ". {type: rule, axis, "
                                + "value, label}: una linea de referencia (objetivo, presupuesto, promedio). {type: label, "
                                + "x, y, text}: un texto que senala un punto (\"Compraste aqui\")",
                        "items", obj("type", "object", "properties", obj(
                                        "type", obj("type", "string", "enum", List.of("rule", "label")),
                                        "axis", obj("type", "string", "enum", List.of("x", "y")),
                                        "value", obj("description", "En rule: numero, fecha o categoria del eje"),
                                        "x", obj("description", "En label: el valor en x"),
                                        "y", obj("description", "En label: el valor en y"),
                                        "label", str("En rule: el nombre de la linea, corto"),
                                        "text", str("En label: el texto, corto"),
                                        "color", token),
                                "required", List.of("type"))),
                "interaction", obj("type", "object", "properties", obj(
                        "cursor", obj("type", "string", "enum", List.of("x", "none"),
                                "description", "x: deslizar por el eje muestra los valores (por defecto). none: sin cursor"),
                        "tooltip", obj("type", "array", "items", obj("type", "string"),
                                "description", "Campos a mostrar al tocar, como [\"o\",\"h\",\"l\",\"c\"] en velas. Opcional"),
                        "highlight", obj("type", "boolean",
                                "description", "Tocar una marca atenua las demas (por defecto si)"))));
        Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
        properties.forEach((key, schema) -> props.putAdditionalProperty(key, JsonValue.from(schema)));
        return Tool.builder()
                .name("show_plot")
                .description("Arma un grafico con capas, marcas y canales (como Vega-Lite); se dibuja animado y se "
                        + "explora tocando. Marcas: bar (vertical si x es categoria o fecha; horizontal si y es la "
                        + "categoria; flotante con y2), line, area, point (con size), rule (de y a y2, como la mecha de "
                        + "una vela), rect (grilla de calor: x e y categorias, color con un campo numerico), arc (dona: "
                        + "theta y color por categoria; va sola) y text (escribe un campo sobre las marcas). Recetas: "
                        + "reparto de un total = arc; avance de metas = bar horizontal con anotacion rule del objetivo; "
                        + "gasto contra presupuesto = bar + anotacion rule; velas = rule (l a h) + bar (o a c) con color "
                        + "{when: \"c >= o\", then: gain, else: loss}; cascada = bar con y y y2 y color condicional; "
                        + "calendario = rect; riesgo contra retorno = point con size. " + BlockTools.USAGE)
                .inputSchema(Tool.InputSchema.builder().properties(props.build())
                        .required(List.of("title", "description", "data", "layers")).build())
                .build();
    }

    /** Valida el grafico, lo guarda como bloque "plot" y devuelve su id. */
    Map<String, Object> run(Map<String, Object> input, AnswerBlocks blocks) {
        return Map.of("id", blocks.add("plot", Map.of("spec", validate(input))));
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> validate(Map<String, Object> input) {
        String title = text(input.get("title"), "title", 80, true);
        String description = text(input.get("description"), "description", 300, true);

        if (!(input.get("data") instanceof List<?> rawRows) || rawRows.isEmpty()) {
            throw new IllegalArgumentException("show_plot necesita 'data': una lista de filas en linea.");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> fields = new LinkedHashSet<>();
        for (Object raw : rawRows.subList(0, Math.min(rawRows.size(), MAX_ROWS))) {
            if (!(raw instanceof Map<?, ?> row)) {
                continue;
            }
            Map<String, Object> clean = new LinkedHashMap<>();
            ((Map<String, Object>) row).forEach((key, value) -> {
                if (fields.size() < MAX_FIELDS || fields.contains(key)) {
                    fields.add(key);
                    clean.put(key, value instanceof Number number ? number.doubleValue()
                            : value == null ? null : truncate(String.valueOf(value), 60));
                }
            });
            rows.add(clean);
        }
        require(!rows.isEmpty(), "Las filas de 'data' tienen que ser objetos.");

        if (!(input.get("layers") instanceof List<?> rawLayers) || rawLayers.isEmpty()) {
            throw new IllegalArgumentException("show_plot necesita 'layers' con al menos una capa.");
        }
        List<Map<String, Object>> layers = new ArrayList<>();
        for (Object raw : rawLayers.subList(0, Math.min(rawLayers.size(), MAX_LAYERS))) {
            require(raw instanceof Map, "Cada capa es un objeto con mark y encoding.");
            layers.add(layer((Map<String, Object>) raw, rows, fields));
        }
        Set<String> marks = new HashSet<>();
        layers.forEach(layer -> marks.add((String) layer.get("mark")));
        require(!marks.contains("arc") || layers.size() == 1, "La dona (arc) va sola, en una capa.");
        require(!marks.contains("rect") || marks.stream().allMatch(m -> m.equals("rect") || m.equals("text")),
                "La grilla (rect) solo se combina con text.");
        require(!marks.equals(Set.of("text")) && !marks.equals(Set.of("rule")),
                "text y rule acompanan a otra marca: agrega la capa principal.");

        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("title", title);
        spec.put("description", description);
        spec.put("data", rows);
        spec.put("layers", layers);
        if (input.get("axes") instanceof Map<?, ?> axes) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (String key : List.of("x", "y")) {
                if (axes.get(key) instanceof Map<?, ?> axis) {
                    clean.put(key, axis((Map<String, Object>) axis));
                }
            }
            spec.put("axes", clean);
        }
        if (input.get("annotations") instanceof List<?> annotations && !annotations.isEmpty()) {
            List<Map<String, Object>> clean = new ArrayList<>();
            for (Object raw : annotations.subList(0, Math.min(annotations.size(), MAX_ANNOTATIONS))) {
                require(raw instanceof Map, "Cada anotacion es un objeto con type.");
                clean.add(annotation((Map<String, Object>) raw));
            }
            spec.put("annotations", clean);
        }
        if (input.get("interaction") instanceof Map<?, ?> interaction) {
            Map<String, Object> clean = new LinkedHashMap<>();
            Object cursor = interaction.get("cursor");
            if ("x".equals(cursor) || "none".equals(cursor)) {
                clean.put("cursor", cursor);
            }
            if (interaction.get("tooltip") instanceof List<?> tooltip) {
                clean.put("tooltip", tooltip.stream().map(String::valueOf).filter(fields::contains).limit(6).toList());
            }
            if (interaction.get("highlight") instanceof Boolean highlight) {
                clean.put("highlight", highlight);
            }
            spec.put("interaction", clean);
        }
        return spec;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> layer(Map<String, Object> raw, List<Map<String, Object>> rows, Set<String> fields) {
        String mark = text(raw.get("mark"), "mark", 10, true);
        require(MARKS.contains(mark), "mark tiene que ser bar, line, area, point, rule, rect, arc o text.");
        require(raw.get("encoding") instanceof Map, "La capa '" + mark + "' necesita 'encoding'.");
        Map<String, Object> encoding = (Map<String, Object>) raw.get("encoding");
        Map<String, Object> cleanEncoding = new LinkedHashMap<>();

        if (mark.equals("arc")) {
            require(encoding.get("theta") instanceof Map<?, ?> theta && theta.get("field") != null,
                    "La dona (arc) necesita theta: {field} con el valor de cada porcion.");
            Map<String, Object> theta = (Map<String, Object>) encoding.get("theta");
            Map<String, Object> clean = new LinkedHashMap<>(numberField(theta.get("field"), "theta", rows, fields));
            if (theta.get("unit") != null && BlockTools.UNITS.contains(String.valueOf(theta.get("unit")))) {
                clean.put("unit", String.valueOf(theta.get("unit")));
            }
            cleanEncoding.put("theta", clean);
            require(encoding.get("color") instanceof Map<?, ?> color && color.get("field") != null,
                    "La dona (arc) necesita color: {field} con el nombre de cada porcion.");
            cleanEncoding.put("color", colorField(String.valueOf(((Map<?, ?>) encoding.get("color")).get("field")), rows, fields));
            return Map.of("mark", mark, "encoding", cleanEncoding);
        }

        Map<String, Object> x = channel(encoding.get("x"), "x", rows, fields);
        Map<String, Object> y = channel(encoding.get("y"), "y", rows, fields);
        cleanEncoding.put("x", x);
        cleanEncoding.put("y", y);

        if (mark.equals("rect")) {
            require(!"quantitative".equals(x.get("type")) && "category".equals(y.get("type")),
                    "En la grilla (rect), x es categoria o fecha e y es categoria; el valor va en color.");
            require(encoding.get("color") instanceof Map, "La grilla (rect) necesita color: {field} numerico.");
            Map<?, ?> color = (Map<?, ?>) encoding.get("color");
            Map<String, Object> clean = new LinkedHashMap<>();
            if (color.get("field") != null) {
                clean.putAll(numberField(color.get("field"), "color", rows, fields));
            }
            if (color.get("value") != null) {
                clean.put("value", token(color.get("value")));
            }
            require(clean.containsKey("field"), "La grilla (rect) necesita color: {field} con un campo numerico.");
            cleanEncoding.put("color", clean);
            return Map.of("mark", mark, "encoding", cleanEncoding);
        }

        boolean horizontal = mark.equals("bar") && "category".equals(y.get("type")) && "quantitative".equals(x.get("type"));
        Map<String, Object> value = horizontal ? x : y;
        require("quantitative".equals(value.get("type")), "En '" + mark + "' el eje de valores tiene que ser quantitative "
                + "(el otro, la categoria o la fecha).");

        for (String end : List.of("x2", "y2")) {
            if (encoding.get(end) instanceof Map<?, ?> channel && channel.get("field") != null) {
                require(mark.equals("bar") || mark.equals("rule"), end + " solo va en bar o rule.");
                cleanEncoding.put(end, numberField(channel.get("field"), end, rows, fields));
            }
        }
        if (mark.equals("rule")) {
            require(cleanEncoding.containsKey("y2") || cleanEncoding.containsKey("x2"),
                    "rule dibuja de y a y2 (o de x a x2): falta el extremo. Para una linea fija usa una anotacion.");
        }
        if (mark.equals("text")) {
            require(encoding.get("text") instanceof Map<?, ?> text && text.get("field") != null,
                    "La capa text necesita text: {field} con lo que se escribe.");
            String field = String.valueOf(((Map<?, ?>) encoding.get("text")).get("field"));
            require(fields.contains(field), "El campo de text '" + field + "' no esta en data.");
            cleanEncoding.put("text", Map.of("field", field));
        }

        if (encoding.get("color") instanceof Map<?, ?> color) {
            if (color.get("when") != null) {
                require(!mark.equals("line") && !mark.equals("area"),
                        "El color condicional va por fila: usalo en bar, point, rule o text, no en " + mark + ".");
                Map<String, Object> clean = new LinkedHashMap<>();
                clean.put("when", expression(color.get("when"), fields));
                clean.put("then", token(color.get("then")));
                clean.put("else", token(color.get("else")));
                cleanEncoding.put("color", clean);
            } else if (color.get("field") != null) {
                cleanEncoding.put("color", colorField(String.valueOf(color.get("field")), rows, fields));
            } else if (color.get("value") != null) {
                cleanEncoding.put("color", Map.of("value", token(color.get("value"))));
            }
        }
        if (mark.equals("point") && encoding.get("size") instanceof Map<?, ?> size && size.get("field") != null) {
            cleanEncoding.put("size", numberField(size.get("field"), "size", rows, fields));
        }

        Map<String, Object> layer = new LinkedHashMap<>();
        layer.put("mark", mark);
        layer.put("encoding", cleanEncoding);
        if ((mark.equals("line") || mark.equals("area")) && "smooth".equals(raw.get("curve"))) {
            layer.put("curve", "smooth");
        }
        if (mark.equals("line") && Boolean.TRUE.equals(raw.get("points"))) {
            layer.put("points", true);
        }
        if ((mark.equals("bar") || mark.equals("area")) && Boolean.FALSE.equals(raw.get("stack"))) {
            layer.put("stack", false);
        }
        return layer;
    }

    private Map<String, Object> channel(Object raw, String name, List<Map<String, Object>> rows, Set<String> fields) {
        if (!(raw instanceof Map<?, ?> channel) || channel.get("field") == null) {
            throw new IllegalArgumentException("Falta el canal '" + name + "' con field y type.");
        }
        String field = String.valueOf(channel.get("field"));
        require(fields.contains(field), "El campo '" + field + "' del canal " + name + " no esta en data. Campos: " + fields);
        String type = channel.get("type") == null ? "quantitative" : String.valueOf(channel.get("type"));
        require(FIELD_TYPES.contains(type), "El type de " + name + " tiene que ser quantitative, category o date.");
        for (Map<String, Object> row : rows) {
            Object value = row.get(field);
            if (value == null) {
                continue;
            }
            if (type.equals("quantitative")) {
                require(value instanceof Double number && Double.isFinite(number),
                        "'" + field + "' es quantitative pero tiene valores que no son numeros.");
            } else if (type.equals("date")) {
                try {
                    LocalDate.parse(String.valueOf(value));
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("'" + field + "' es date: las fechas van como YYYY-MM-DD.");
                }
            }
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        clean.put("field", field);
        clean.put("type", type);
        String title = text(channel.get("title"), "title", 40, false);
        if (title != null) {
            clean.put("title", title);
        }
        return clean;
    }

    /** Un canal que solo admite un campo numerico (y2, size, theta, la intensidad del rect). */
    private Map<String, Object> numberField(Object field, String name, List<Map<String, Object>> rows, Set<String> fields) {
        return Map.of("field", channel(Map.of("field", field, "type", "quantitative"), name, rows, fields).get("field"));
    }

    private static Map<String, Object> colorField(String field, List<Map<String, Object>> rows, Set<String> fields) {
        require(fields.contains(field), "El campo de color '" + field + "' no esta en data.");
        Set<String> series = new HashSet<>();
        rows.forEach(row -> series.add(String.valueOf(row.get(field))));
        require(series.size() <= MAX_SERIES, "El color por '" + field + "' da " + series.size()
                + " series; el maximo es " + MAX_SERIES + ". Agrupa las mas chicas en 'Otros'.");
        return Map.of("field", field);
    }

    /** Valida una expresion de color: campo, comparador y numero, campo o texto. */
    static String expression(Object raw, Set<String> fields) {
        String text = String.valueOf(raw);
        Matcher match = EXPRESSION.matcher(text);
        require(match.matches(), "No entiendo la expresion \"" + truncate(text, 60) + "\": usa campo, un comparador "
                + "(>=, <=, >, <, ==, !=) y un numero, otro campo o un 'texto'. Ejemplo: \"c >= o\".");
        require(fields.contains(match.group(1)), "El campo '" + match.group(1) + "' de la expresion no esta en data.");
        String right = match.group(3);
        if (Character.isLetter(right.charAt(0)) || right.charAt(0) == '_') {
            require(fields.contains(right), "El campo '" + right + "' de la expresion no esta en data.");
        }
        return match.group(1) + " " + match.group(2) + " " + right;
    }

    private static String token(Object raw) {
        String token = String.valueOf(raw);
        require(COLOR_TOKENS.contains(token), "El color tiene que ser un token de Cash-Out: " + TOKEN_LIST + ".");
        return token;
    }

    private static Map<String, Object> annotation(Map<String, Object> raw) {
        Map<String, Object> clean = new LinkedHashMap<>();
        String type = String.valueOf(raw.get("type"));
        if (type.equals("rule")) {
            String axis = String.valueOf(raw.get("axis"));
            require(axis.equals("x") || axis.equals("y"), "La anotacion rule necesita axis: x o y.");
            clean.put("type", "rule");
            clean.put("axis", axis);
            clean.put("value", position(raw.get("value"), "value"));
            String label = text(raw.get("label"), "label", 40, false);
            if (label != null) {
                clean.put("label", label);
            }
        } else if (type.equals("label")) {
            clean.put("type", "label");
            clean.put("x", position(raw.get("x"), "x"));
            clean.put("y", position(raw.get("y"), "y"));
            clean.put("text", text(raw.get("text"), "text", 40, true));
        } else {
            throw new IllegalArgumentException("Las anotaciones son de type rule o label.");
        }
        if (raw.get("color") != null) {
            clean.put("color", token(raw.get("color")));
        }
        return clean;
    }

    /** Una posicion de anotacion: un numero, o el texto de una fecha o categoria del eje. */
    private static Object position(Object raw, String name) {
        if (raw instanceof Number number && Double.isFinite(number.doubleValue())) {
            return number.doubleValue();
        }
        String text = text(raw, name, 60, true);
        return text;
    }

    private static Map<String, Object> axis(Map<String, Object> raw) {
        Map<String, Object> axis = new LinkedHashMap<>();
        String title = text(raw.get("title"), "title", 40, false);
        if (title != null) {
            axis.put("title", title);
        }
        if (raw.get("unit") != null && BlockTools.UNITS.contains(String.valueOf(raw.get("unit")))) {
            axis.put("unit", String.valueOf(raw.get("unit")));
        }
        if (raw.get("zero") instanceof Boolean zero) {
            axis.put("zero", zero);
        }
        return axis;
    }

    private static String text(Object value, String name, int max, boolean required) {
        if (value == null || String.valueOf(value).isBlank()) {
            require(!required, "Falta '" + name + "'.");
            return null;
        }
        return truncate(String.valueOf(value).strip(), max);
    }

    private static String truncate(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    private static Map<String, Object> str(String description) {
        return obj("type", "string", "description", description);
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
