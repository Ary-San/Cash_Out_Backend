package com.checkout.backend.ai.assistant;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Los bloques sin grafico: validacion, recortes y como se arma la respuesta con las marcas [[id]]. */
class BlockToolsTest {

    private final BlockTools tools = new BlockTools();

    @Test
    @DisplayName("La respuesta pone cada bloque donde Claude escribio su marca; sin marca va al final y una marca suelta se borra")
    void composeFollowsMarkers() {
        AnswerBlocks blocks = new AnswerBlocks();
        tools.run("show_callout", Map.of("tone", "tip", "text", "Baja el delivery."), blocks);
        tools.run("show_metrics", Map.of("items", List.of(Map.of("label", "Gastaste", "value", 305, "unit", "PEN"))), blocks);

        List<Map<String, Object>> answer = blocks.compose("Este mes gastaste menos.\n\n[[b2]]\n\nUn consejo:\n[[b9]]");

        assertThat(answer).extracting(block -> block.get("kind")).containsExactly("text", "metrics", "text", "callout");
        assertThat(AnswerBlocks.plain("Hola\n\n[[b1]]\n\n\n\nChau")).isEqualTo("Hola\n\nChau");
    }

    @Test
    @DisplayName("Una respuesta simple no lleva bloques: solo texto")
    void plainTextAnswer() {
        assertThat(new AnswerBlocks().compose("Tienes S/ 1,392.50."))
                .containsExactly(Map.of("kind", "text", "markdown", "Tienes S/ 1,392.50."));
    }

    @Test
    @DisplayName("Cifras, ranking y linea de tiempo se validan, se ordenan y se recortan")
    void validatesAndSorts() {
        AnswerBlocks blocks = new AnswerBlocks();
        tools.run("show_ranking", Map.of("unit", "PEN", "items", List.of(
                Map.of("label", "Ocio", "value", 35), Map.of("label", "Comida", "value", 60.5))), blocks);
        tools.run("show_timeline", Map.of("items", List.of(
                Map.of("date", "2026-11-20", "title", "Compraste AAPL", "tone", "gain"),
                Map.of("date", "2026-11-02", "title", "Abriste tu portafolio", "tone", "raro"))), blocks);

        List<Map<String, Object>> answer = blocks.compose("");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> ranking = (List<Map<String, Object>>) answer.get(0).get("items");
        assertThat(ranking.get(0).get("label")).isEqualTo("Comida");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> events = (List<Map<String, Object>>) answer.get(1).get("items");
        assertThat(events.get(0).get("date")).isEqualTo("2026-11-02");
        assertThat(events.get(0).get("tone")).isEqualTo("neutral");
    }

    @Test
    @DisplayName("Lo que no tiene sentido se rechaza con un mensaje para que Claude lo corrija")
    void rejectsWithGuidance() {
        AnswerBlocks blocks = new AnswerBlocks();
        assertThatThrownBy(() -> tools.run("show_table", Map.of("columns", List.of(Map.of("key", "a", "label", "A")),
                "rows", List.of(Map.of("a", 1))), blocks)).hasMessageContaining("una fila");
        assertThatThrownBy(() -> tools.run("show_metrics", Map.of("items", List.of(Map.of("label", "x", "value", 1,
                "unit", "EUR"))), blocks)).hasMessageContaining("unit");
        assertThatThrownBy(() -> tools.run("show_callout", Map.of("tone", "grito", "text", "!"), blocks))
                .hasMessageContaining("tone");
        assertThat(blocks.size()).isZero();
    }

    @Test
    @DisplayName("Hay un tope de seguridad de bloques visuales por respuesta")
    void safetyCap() {
        AnswerBlocks blocks = new AnswerBlocks();
        for (int i = 0; i < AnswerBlocks.MAX_VISUAL_BLOCKS; i++) {
            tools.run("show_callout", Map.of("tone", "info", "text", "Dato " + i), blocks);
        }
        assertThatThrownBy(() -> tools.run("show_callout", Map.of("tone", "info", "text", "Uno mas"), blocks))
                .hasMessageContaining("maximo");
    }

    @Test
    @DisplayName("La tabla solo deja las columnas declaradas y los numeros como numeros")
    void tableCleansRows() {
        AnswerBlocks blocks = new AnswerBlocks();
        tools.run("show_table", Map.of(
                "columns", List.of(Map.of("key", "d", "label", "Fecha"), Map.of("key", "m", "label", "Monto", "unit", "PEN")),
                "rows", List.of(Map.of("d", "21/11", "m", 320, "extra", "x"), Map.of("d", "03/11", "m", 42.5))), blocks);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) blocks.compose("").get(0).get("rows");
        assertThat(rows.get(0)).containsOnlyKeys("d", "m");
        assertThat(rows.get(0).get("m")).isEqualTo(320.0);
    }

}
