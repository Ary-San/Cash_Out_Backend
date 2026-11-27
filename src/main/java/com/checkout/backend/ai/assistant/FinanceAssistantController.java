package com.checkout.backend.ai.assistant;

import com.checkout.backend.ai.assistant.ChatDtos.ChatRequest;
import com.checkout.backend.ai.assistant.ChatDtos.ChatResponse;
import com.checkout.backend.ai.assistant.ChatDtos.StatusResponse;
import com.checkout.backend.user.service.CurrentUserProvider;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** El chat con el asistente de finanzas: preguntas sobre los propios datos, con graficos. */
@RestController
@RequestMapping("/finance-assistant")
public class FinanceAssistantController {

    private final FinanceAssistantService assistant;
    private final CurrentUserProvider currentUser;

    public FinanceAssistantController(FinanceAssistantService assistant, CurrentUserProvider currentUser) {
        this.assistant = assistant;
        this.currentUser = currentUser;
    }

    /** GET /api/v1/finance-assistant/status: si esta encendido y cuantas preguntas quedan hoy. */
    @GetMapping("/status")
    public ResponseEntity<StatusResponse> status() {
        return ResponseEntity.ok(assistant.status(currentUser.requireCurrentUser()));
    }

    /**
     * POST /api/v1/finance-assistant/chat
     *
     * 503 si el backend no tiene ANTHROPIC_API_KEY o Claude no responde; 429 si
     * ya se usaron las preguntas del dia.
     */
    @PostMapping("/chat")
    public ResponseEntity<ChatResponse> chat(@Valid @RequestBody ChatRequest request) {
        return ResponseEntity.ok(assistant.chat(currentUser.requireCurrentUser(), request));
    }

}
