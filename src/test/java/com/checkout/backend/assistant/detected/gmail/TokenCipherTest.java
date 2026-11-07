package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.security.JwtProperties;
import java.time.Duration;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TokenCipherTest {

    private final TokenCipher cipher = new TokenCipher("",
            new JwtProperties("clave-de-pruebas-que-supera-los-32-caracteres-exigidos", Duration.ofMinutes(15), Duration.ofDays(30)));

    @Test
    @DisplayName("Cifra y descifra, y el mismo permiso cifrado dos veces no se parece")
    void roundTrip() {
        String a = cipher.encrypt("1//refresh-token-de-google");
        String b = cipher.encrypt("1//refresh-token-de-google");

        assertThat(a).isNotEqualTo(b).doesNotContain("refresh");
        assertThat(cipher.decrypt(a)).isEqualTo("1//refresh-token-de-google");
    }

    @Test
    @DisplayName("Un valor alterado no se descifra")
    void detectsTampering() {
        byte[] bytes = Base64.getDecoder().decode(cipher.encrypt("permiso"));
        bytes[bytes.length - 1] ^= 1;

        assertThatThrownBy(() -> cipher.decrypt(Base64.getEncoder().encodeToString(bytes))).isInstanceOf(IllegalStateException.class);
    }
}
