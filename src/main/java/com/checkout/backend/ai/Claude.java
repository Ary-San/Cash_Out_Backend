package com.checkout.backend.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * El acceso a Claude, y si esta disponible.
 *
 * Sin ANTHROPIC_API_KEY no se crea el cliente: el parser vuelve al de reglas y
 * el asistente responde que no esta disponible. Asi el backend arranca y se
 * prueba sin gastar, y la key vive solo en el servidor (SSM en AWS), nunca en
 * los fronts.
 */
@Component
public class Claude {

    private static final Logger log = LoggerFactory.getLogger(Claude.class);

    private final AnthropicClient client;
    private final String parserModel;
    private final String assistantModel;

    public Claude(@Value("${app.ai.api-key:}") String apiKey,
                  @Value("${app.ai.parser-model:claude-haiku-5-5}") String parserModel,
                  @Value("${app.ai.assistant-model:claude-sonnet-5-5}") String assistantModel,
                  @Value("${app.ai.timeout-seconds:20}") long timeoutSeconds) {
        this.parserModel = parserModel;
        this.assistantModel = assistantModel;
        if (apiKey == null || apiKey.isBlank()) {
            this.client = null;
            log.info("Claude apagado: no hay ANTHROPIC_API_KEY. El parser usa las reglas y el asistente no responde.");
        } else {
            // Un reintento: el SDK ya reintenta 429 y 5xx; mas reintentos alargan la espera de quien escribe.
            this.client = AnthropicOkHttpClient.builder()
                    .apiKey(apiKey)
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .maxRetries(1)
                    .build();
        }
    }

    public Optional<AnthropicClient> client() {
        return Optional.ofNullable(client);
    }

    public boolean available() {
        return client != null;
    }

    public String parserModel() {
        return parserModel;
    }

    public String assistantModel() {
        return assistantModel;
    }

}
