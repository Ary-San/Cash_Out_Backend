package com.checkout.backend.whatsapp;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Un mensaje de WhatsApp se atiende una vez, aunque Twilio lo entregue varias. */
class WhatsAppRepliesTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-27T10:00:00Z"), ZoneId.of("America/Lima"));

    @Test
    @DisplayName("El reintento del mismo MessageSid no repite el trabajo y recibe la misma respuesta")
    void theSameMessageIsHandledOnce() {
        WhatsAppReplies replies = new WhatsAppReplies(CLOCK);
        AtomicInteger veces = new AtomicInteger();

        String first = replies.replyTo("SM1", () -> "Anoté " + veces.incrementAndGet());
        String retry = replies.replyTo("SM1", () -> "Anoté " + veces.incrementAndGet());

        assertThat(first).isEqualTo("Anoté 1");
        assertThat(retry).isEqualTo("Anoté 1");
        assertThat(veces).hasValue(1);
    }

    @Test
    @DisplayName("Otro mensaje se atiende aparte, y sin MessageSid no hay nada que reconocer")
    void differentMessagesAreHandledSeparately() {
        WhatsAppReplies replies = new WhatsAppReplies(CLOCK);
        AtomicInteger veces = new AtomicInteger();

        assertThat(replies.replyTo("SM1", () -> "n" + veces.incrementAndGet())).isEqualTo("n1");
        assertThat(replies.replyTo("SM2", () -> "n" + veces.incrementAndGet())).isEqualTo("n2");
        assertThat(replies.replyTo(null, () -> "n" + veces.incrementAndGet())).isEqualTo("n3");
        assertThat(replies.replyTo(null, () -> "n" + veces.incrementAndGet())).isEqualTo("n4");
    }

    @Test
    @DisplayName("Si falla, el mensaje no queda atendido: el reintento lo vuelve a intentar")
    void aFailureCanBeRetried() {
        WhatsAppReplies replies = new WhatsAppReplies(CLOCK);

        assertThatThrownBy(() -> replies.replyTo("SM1", () -> {
            throw new IllegalStateException("la base no respondio");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(replies.replyTo("SM1", () -> "Anoté")).isEqualTo("Anoté");
    }

}
