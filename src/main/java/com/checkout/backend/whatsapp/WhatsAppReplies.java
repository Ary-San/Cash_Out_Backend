package com.checkout.backend.whatsapp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Atiende cada mensaje de WhatsApp una sola vez, aunque Twilio lo entregue
 * varias.
 *
 * Twilio espera la respuesta del webhook unos quince segundos y, si no llega,
 * vuelve a mandar el mismo mensaje. Leer una frase con Claude puede tardar mas
 * que eso, y entonces pasaba lo peor de los dos mundos: el gasto quedaba
 * anotado, la persona no recibia respuesta, y el reintento de Twilio lo anotaba
 * otra vez.
 *
 * La clave es el MessageSid, que Twilio repite en cada reintento del mismo
 * mensaje. El primero hace el trabajo; el reintento no lo repite, espera un rato
 * al resultado del primero y responde eso mismo. Asi un mensaje lento termina
 * contestado por el segundo intento en vez de duplicarse.
 *
 * En memoria: con una sola tarea en ECS alcanza para la ventana de reintentos de
 * Twilio, que son segundos. Si el servidor se reinicia justo en medio, un
 * reintento podria repetir el trabajo; a cambio no hace falta una tabla ni una
 * escritura por mensaje.
 */
@Component
public class WhatsAppReplies {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppReplies.class);

    /** Cuanto espera un reintento al resultado del primer intento, sin pasarse del limite de Twilio. */
    static final Duration RETRY_WAIT = Duration.ofSeconds(10);
    /** Pasado esto, el mismo MessageSid ya no puede llegar: Twilio dejo de reintentar hace rato. */
    static final Duration KEEP = Duration.ofHours(1);

    private record Answer(CompletableFuture<String> reply, Instant at) {
    }

    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final Clock clock;

    public WhatsAppReplies(Clock clock) {
        this.clock = clock;
    }

    /**
     * La respuesta para este mensaje: la calcula si es la primera vez que llega,
     * o devuelve la del primer intento si es un reintento.
     *
     * @param messageSid el id de Twilio; sin el no se puede reconocer el
     *                   reintento y se atiende sin red de proteccion
     */
    public String replyTo(String messageSid, Supplier<String> work) {
        if (messageSid == null || messageSid.isBlank()) {
            return work.get();
        }
        Instant now = Instant.now(clock);
        answers.values().removeIf(answer -> answer.at().isBefore(now.minus(KEEP)));

        Answer mine = new Answer(new CompletableFuture<>(), now);
        Answer first = answers.putIfAbsent(messageSid, mine);
        if (first != null) {
            return waitFor(first, messageSid);
        }
        try {
            String reply = work.get();
            mine.reply().complete(reply);
            return reply;
        } catch (RuntimeException e) {
            // Que un reintento pueda intentarlo de nuevo: esto no se atendio.
            answers.remove(messageSid, mine);
            mine.reply().completeExceptionally(e);
            throw e;
        }
    }

    private String waitFor(Answer first, String messageSid) {
        try {
            return first.reply().get(RETRY_WAIT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            log.info("Reintento de Twilio del mensaje {} mientras el primero sigue en curso.", messageSid);
            return "Estoy terminando de anotar tu mensaje anterior. Dame unos segundos y revisa Cash-Out.";
        } catch (ExecutionException e) {
            return "No pude atender ese mensaje. Intenta de nuevo en un rato.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "No pude atender ese mensaje. Intenta de nuevo en un rato.";
        }
    }

    /** Borra lo recordado; lo usan las pruebas, que repiten MessageSid entre casos. */
    public void clear() {
        answers.clear();
    }

}
