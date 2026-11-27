package com.checkout.backend.ai.assistant;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;

/** Lo que viaja entre los fronts y el asistente de finanzas. */
public final class ChatDtos {

    private ChatDtos() {
    }

    /**
     * La conversacion la guarda el front y la manda entera: el servidor no
     * guarda chats (son datos de finanzas, mejor no acumularlos). Solo texto:
     * los resultados de las herramientas nunca vienen del cliente.
     */
    public record ChatRequest(@NotEmpty @Size(max = 40) List<@Valid Turn> messages) {
    }

    /** @param role "user" o "assistant" */
    public record Turn(@NotBlank @Pattern(regexp = "user|assistant") String role,
                       @NotBlank @Size(max = 4000) String content) {
    }

    /**
     * @param reply     la respuesta en texto plano (sin bloques): para WhatsApp, el lector de pantalla y el historial
     * @param blocks    la respuesta como bloques en orden: {"kind": "text", "markdown": ...} y los visuales
     *                  (metrics, table, ranking, comparison, timeline, callout, steps, plot)
     * @param remaining preguntas que le quedan hoy
     */
    public record ChatResponse(String reply, List<Map<String, Object>> blocks, int remaining) {
    }

    /** @param available false si el backend no tiene ANTHROPIC_API_KEY */
    public record StatusResponse(boolean available, int remaining) {
    }

}
