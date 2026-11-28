package com.checkout.backend.savings.split;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SplitPhraseTest {

    @Test
    @DisplayName("Saca cuántos son y los nombres, y no confunde frases sin nombres")
    void reads() {
        assertThat(SplitPhrase.read("cena 120 entre 4 con Ana y Luis")).isEqualTo(new SplitPhrase.Hint(4, java.util.List.of("Ana", "Luis")));
        assertThat(SplitPhrase.read("pizza 60 entre tres con ana, luis e Inés ayer").names()).containsExactly("Ana", "Luis", "Inés");
        assertThat(SplitPhrase.read("taxi 20 a medias con Pedro").people()).isEqualTo(2);
        assertThat(SplitPhrase.read("almuerzo 30 con los del curso").names()).isEmpty();
        assertThat(SplitPhrase.read("menú 12").people()).isNull();
        assertThat(SplitPhrase.read("cena entre 1").people()).isNull();
        assertThat(SplitPhrase.read(null).names()).isEmpty();
    }
}
