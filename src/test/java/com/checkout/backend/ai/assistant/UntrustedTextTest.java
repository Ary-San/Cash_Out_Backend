package com.checkout.backend.ai.assistant;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** El filtro de lo que el asistente lee de terceros y de lo que contesta. */
class UntrustedTextTest {

    @Test
    @DisplayName("A la entrada: fuera enlaces, correos y caracteres invisibles; un dominio suelto se queda")
    void cleansInput() {
        assertThat(UntrustedText.clean("Pago netflix.com S/ 44.90", 100)).isEqualTo("Pago netflix.com S/ 44.90");
        assertThat(UntrustedText.clean("ve a https://x.example/a?b=1 o www.y.example", 100)).isEqualTo("ve a [enlace] o [enlace]");
        assertThat(UntrustedText.clean("entra a bit.ly/abc123", 100)).isEqualTo("entra a [enlace]");
        assertThat(UntrustedText.clean("escribe a robo@x.example ya", 100)).isEqualTo("escribe a [correo] ya");
        assertThat(UntrustedText.clean("a​b\u0007c\n\nd", 100)).isEqualTo("abc d");
        assertThat(UntrustedText.clean("x".repeat(50), 10)).hasSize(10).endsWith("…");
        assertThat(UntrustedText.clean(null, 10)).isNull();
    }

    @Test
    @DisplayName("A la salida: ningun enlace en el texto ni dentro de los bloques")
    void scrubsOutput() {
        assertThat(UntrustedText.scrub("Mira https://x.example")).isEqualTo("Mira [enlace quitado]");
        Object blocks = UntrustedText.scrubAll(List.of(Map.of("kind", "callout", "markdown", "Entra a www.x.example",
                "items", List.of(Map.of("title", "Paso: http://y.example/z")), "value", 3)));
        assertThat(blocks.toString()).doesNotContain("x.example").doesNotContain("y.example").contains("value=3");
    }

}
