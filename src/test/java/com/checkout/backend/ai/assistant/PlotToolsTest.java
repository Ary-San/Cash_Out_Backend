package com.checkout.backend.ai.assistant;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** La gramatica de show_plot: lo que se acepta, lo que se corrige y lo que se rechaza con una pista para Claude. */
class PlotToolsTest {

    private final PlotTools tools = new PlotTools();

    private static List<Map<String, Object>> months() {
        return List.of(Map.of("mes", "2026-09-01", "serie", "NVDA", "v", 100), Map.of("mes", "2026-10-01", "serie", "NVDA", "v", 112),
                Map.of("mes", "2026-09-01", "serie", "S&P 500", "v", 100), Map.of("mes", "2026-10-01", "serie", "S&P 500", "v", 103));
    }

    @Test
    @DisplayName("Dos lineas en base 100 con color por serie y puntos encima: se acepta y se limpia")
    void validLayers() {
        Map<String, Object> spec = tools.validate(Map.of(
                "title", "NVDA vs S&P 500", "description", "NVDA subio 12 % y el indice 3 %",
                "data", months(),
                "layers", List.of(
                        Map.of("mark", "line", "curve", "smooth", "encoding", Map.of("x", Map.of("field", "mes", "type", "date"),
                                "y", Map.of("field", "v", "type", "quantitative"), "color", Map.of("field", "serie"))),
                        Map.of("mark", "point", "encoding", Map.of("x", Map.of("field", "mes", "type", "date"),
                                "y", Map.of("field", "v", "type", "quantitative"), "color", Map.of("value", "accent")))),
                "axes", Map.of("y", Map.of("unit", "PERCENT", "zero", false, "raro", 1)),
                "extra", "se ignora"));

        assertThat(spec).containsOnlyKeys("title", "description", "data", "layers", "axes");
        assertThat((List<?>) spec.get("layers")).hasSize(2);
        @SuppressWarnings("unchecked")
        Map<String, Object> axes = (Map<String, Object>) spec.get("axes");
        assertThat(axes.get("y")).isEqualTo(Map.of("unit", "PERCENT", "zero", false));
    }

    @Test
    @DisplayName("Barras horizontales: la categoria en y y el valor en x")
    void horizontalBars() {
        Map<String, Object> spec = tools.validate(Map.of("title", "Gasto", "description", "Comida es lo que mas pesa",
                "data", List.of(Map.of("cat", "Comida", "s", 160), Map.of("cat", "Ocio", "s", 60)),
                "layers", List.of(Map.of("mark", "bar", "encoding", Map.of("y", Map.of("field", "cat", "type", "category"),
                        "x", Map.of("field", "s", "type", "quantitative"))))));
        assertThat((List<?>) spec.get("layers")).hasSize(1);
    }

    @Test
    @DisplayName("Lo que no cuadra se rechaza con una pista: campo inexistente, tipo equivocado, marca desconocida, color libre")
    void rejectsWithGuidance() {
        Map<String, Object> base = Map.of("title", "x", "description", "y", "data", months());
        assertThatThrownBy(() -> tools.validate(with(base, layer("line", "mes", "date", "nope"))))
                .hasMessageContaining("no esta en data");
        assertThatThrownBy(() -> tools.validate(with(base, layer("line", "mes", "date", "serie"))))
                .hasMessageContaining("quantitative");
        assertThatThrownBy(() -> tools.validate(with(base, Map.of("mark", "pie", "encoding", Map.of()))))
                .hasMessageContaining("bar, line, area, point, rule, rect, arc o text");
        assertThatThrownBy(() -> tools.validate(with(base, Map.of("mark", "bar", "encoding", Map.of(
                "x", Map.of("field", "mes", "type", "date"), "y", Map.of("field", "v", "type", "quantitative"),
                "color", Map.of("value", "#ff0000"))))))
                .hasMessageContaining("token");
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "data", months(), "layers", List.of())))
                .hasMessageContaining("description");
    }

    @Test
    @DisplayName("Fechas mal escritas y demasiadas series se rechazan; las filas se recortan al limite")
    void limits() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < PlotTools.MAX_ROWS + 50; i++) {
            rows.add(Map.of("d", "2026-11-01", "v", i, "s", "serie " + (i % 9)));
        }
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", rows,
                "layers", List.of(Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                        "y", Map.of("field", "v", "type", "quantitative"), "color", Map.of("field", "s")))))))
                .hasMessageContaining("maximo es 7");

        Map<String, Object> ok = tools.validate(Map.of("title", "x", "description", "y", "data", rows,
                "layers", List.of(Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                        "y", Map.of("field", "v", "type", "quantitative"))))));
        assertThat((List<?>) ok.get("data")).hasSize(PlotTools.MAX_ROWS);

        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y",
                "data", List.of(Map.of("d", "21/11/2026", "v", 1)),
                "layers", List.of(Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                        "y", Map.of("field", "v", "type", "quantitative")))))))
                .hasMessageContaining("YYYY-MM-DD");
    }

    @Test
    @DisplayName("El grafico queda como bloque 'plot' con su spec y Claude recibe el id")
    void storesBlock() {
        AnswerBlocks blocks = new AnswerBlocks();
        Map<String, Object> result = tools.run(Map.of("title", "x", "description", "y", "data", months(),
                "layers", List.of(layer("line", "mes", "date", "v"))), blocks);
        assertThat(result).containsEntry("id", "b1");
        assertThat(blocks.compose("").get(0)).containsEntry("kind", "plot").containsKey("spec");
    }

    private static List<Map<String, Object>> candles() {
        return List.of(Map.of("d", "2026-11-20", "o", 228, "h", 236, "l", 227, "c", 235),
                Map.of("d", "2026-11-21", "o", 235, "h", 237, "l", 229, "c", 230));
    }

    @Test
    @DisplayName("Velas: rule de minimo a maximo y barra flotante de apertura a cierre con color condicional")
    void candlesWithExpressions() {
        Map<String, Object> spec = tools.validate(Map.of("title", "AAPL", "description", "Subio el jueves y bajo el viernes",
                "data", candles(),
                "layers", List.of(
                        Map.of("mark", "rule", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                                "y", Map.of("field", "l", "type", "quantitative"), "y2", Map.of("field", "h"))),
                        Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                                "y", Map.of("field", "o", "type", "quantitative"), "y2", Map.of("field", "c"),
                                "color", Map.of("when", "  c>=o ", "then", "gain", "else", "loss")))),
                "interaction", Map.of("tooltip", List.of("o", "h", "l", "c", "nope"), "highlight", false)));

        @SuppressWarnings("unchecked")
        Map<String, Object> bar = (Map<String, Object>) ((List<?>) spec.get("layers")).get(1);
        assertThat(bar.get("encoding").toString()).contains("y2={field=c}").contains("when=c >= o");
        assertThat(spec.get("interaction")).isEqualTo(Map.of("tooltip", List.of("o", "h", "l", "c"), "highlight", false));
    }

    @Test
    @DisplayName("Las expresiones son una comparacion simple y nada mas: lo demas se rechaza sin ejecutarse")
    void expressionsAreNeverCode() {
        assertThat(PlotTools.expression("monto > 200", Set.of("monto"))).isEqualTo("monto > 200");
        assertThat(PlotTools.expression("cat == 'Comida'", Set.of("cat"))).isEqualTo("cat == 'Comida'");
        for (String bad : List.of("c >= o; alert(1)", "c >= o && h > 2", "fetch('x')", "c => o", "constructor.x > 1")) {
            assertThatThrownBy(() -> PlotTools.expression(bad, Set.of("c", "o", "h")))
                    .as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> PlotTools.expression("x > o", Set.of("o"))).hasMessageContaining("'x'");
        // En una linea no hay color por fila.
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", candles(),
                "layers", List.of(Map.of("mark", "line", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                        "y", Map.of("field", "c", "type", "quantitative"),
                        "color", Map.of("when", "c >= o", "then", "gain", "else", "loss")))))))
                .hasMessageContaining("por fila");
    }

    @Test
    @DisplayName("Dona sola, grilla de calor con intensidad numerica, text sobre barras y reglas que necesitan su extremo")
    void newMarks() {
        List<Map<String, Object>> cats = List.of(Map.of("cat", "Comida", "s", 300), Map.of("cat", "Ocio", "s", 100));
        Map<String, Object> donut = tools.validate(Map.of("title", "Reparto", "description", "Comida pesa 75 %", "data", cats,
                "layers", List.of(Map.of("mark", "arc", "encoding", Map.of("theta", Map.of("field", "s", "unit", "PEN"),
                        "color", Map.of("field", "cat"))))));
        assertThat(((List<?>) donut.get("layers")).get(0).toString()).contains("theta={field=s, unit=PEN}");

        Map<String, Object> arc = Map.of("mark", "arc", "encoding", Map.of("theta", Map.of("field", "s"), "color", Map.of("field", "cat")));
        Map<String, Object> bars = Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "cat", "type", "category"),
                "y", Map.of("field", "s", "type", "quantitative")));
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", cats, "layers", List.of(arc, bars))))
                .hasMessageContaining("va sola");

        List<Map<String, Object>> days = List.of(Map.of("dia", "Lun", "semana", "S1", "monto", 40),
                Map.of("dia", "Mar", "semana", "S1", "monto", 0));
        Map<String, Object> grid = tools.validate(Map.of("title", "Calendario", "description", "Los lunes gastas mas", "data", days,
                "layers", List.of(Map.of("mark", "rect", "encoding", Map.of("x", Map.of("field", "dia", "type", "category"),
                        "y", Map.of("field", "semana", "type", "category"),
                        "color", Map.of("field", "monto", "value", "expense"))))));
        assertThat(((List<?>) grid.get("layers")).get(0).toString()).contains("monto").contains("expense");
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", days,
                "layers", List.of(Map.of("mark", "rect", "encoding", Map.of("x", Map.of("field", "dia", "type", "category"),
                        "y", Map.of("field", "semana", "type", "category"), "color", Map.of("field", "dia")))))))
                .hasMessageContaining("quantitative");

        Map<String, Object> text = Map.of("mark", "text", "encoding", Map.of("x", Map.of("field", "cat", "type", "category"),
                "y", Map.of("field", "s", "type", "quantitative"), "text", Map.of("field", "s")));
        assertThat((List<?>) tools.validate(Map.of("title", "x", "description", "y", "data", cats, "layers", List.of(bars, text)))
                .get("layers")).hasSize(2);
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", cats, "layers", List.of(text))))
                .hasMessageContaining("acompanan");
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", candles(),
                "layers", List.of(Map.of("mark", "bar", "encoding", Map.of("x", Map.of("field", "d", "type", "date"),
                        "y", Map.of("field", "c", "type", "quantitative"))), Map.of("mark", "rule", "encoding",
                        Map.of("x", Map.of("field", "d", "type", "date"), "y", Map.of("field", "l", "type", "quantitative")))))))
                .hasMessageContaining("extremo");
    }

    @Test
    @DisplayName("Anotaciones: linea de objetivo y etiqueta de un punto; tipo o color desconocido se rechaza")
    void annotations() {
        Map<String, Object> spec = tools.validate(Map.of("title", "Meta", "description", "Te faltan S/ 200", "data", months(),
                "layers", List.of(layer("bar", "mes", "date", "v")),
                "annotations", List.of(Map.of("type", "rule", "axis", "y", "value", 150, "label", "Tu meta", "color", "accent"),
                        Map.of("type", "label", "x", "2026-10-01", "y", 112, "text", "Compraste aqui"))));
        assertThat(spec.get("annotations")).isEqualTo(List.of(
                Map.of("type", "rule", "axis", "y", "value", 150.0, "label", "Tu meta", "color", "accent"),
                Map.of("type", "label", "x", "2026-10-01", "y", 112.0, "text", "Compraste aqui")));
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", months(),
                "layers", List.of(layer("bar", "mes", "date", "v")), "annotations", List.of(Map.of("type", "flecha")))))
                .hasMessageContaining("rule o label");
        assertThatThrownBy(() -> tools.validate(Map.of("title", "x", "description", "y", "data", months(),
                "layers", List.of(layer("bar", "mes", "date", "v")),
                "annotations", List.of(Map.of("type", "rule", "axis", "y", "value", 1, "color", "red")))))
                .hasMessageContaining("token");
    }

    @Test
    @DisplayName("La definicion sale siempre igual y en el mismo orden: asi se cachea el prompt")
    void definitionIsStable() {
        String first = tools.definition().toString();
        assertThat(new PlotTools().definition().toString()).isEqualTo(first);
        assertThat(first.indexOf("title=")).isLessThan(first.indexOf("description=")).isLessThan(first.indexOf("layers="));
        assertThat(first).contains("enum=[series-1, series-2, series-3").contains("enum=[PEN, USD, PERCENT, TOKENS, COUNT]");
    }


    private static Map<String, Object> layer(String mark, String x, String xType, String y) {
        return Map.of("mark", mark, "encoding", Map.of("x", Map.of("field", x, "type", xType),
                "y", Map.of("field", y, "type", "quantitative")));
    }

    private static Map<String, Object> with(Map<String, Object> base, Map<String, Object> layer) {
        Map<String, Object> input = new java.util.HashMap<>(base);
        input.put("layers", List.of(layer));
        return input;
    }

}
