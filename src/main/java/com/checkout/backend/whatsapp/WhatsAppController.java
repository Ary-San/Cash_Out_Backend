package com.checkout.backend.whatsapp;

import com.checkout.backend.user.service.CurrentUserProvider;
import com.checkout.backend.whatsapp.WhatsAppService.Status;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * WhatsApp: vincular el numero desde la app, y el webhook por el que Twilio
 * entrega los mensajes.
 *
 * El webhook es publico (Twilio no tiene sesion) y se protege con la firma
 * X-Twilio-Signature. Sin TWILIO_AUTH_TOKEN configurado no atiende nada: un
 * webhook sin firma que validar seria una puerta para anotar gastos ajenos.
 */
@RestController
@RequestMapping("/whatsapp")
public class WhatsAppController {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppController.class);

    private final WhatsAppService whatsapp;
    private final CurrentUserProvider currentUser;
    private final String authToken;
    private final String webhookUrl;

    public WhatsAppController(WhatsAppService whatsapp, CurrentUserProvider currentUser,
                              @Value("${app.whatsapp.twilio-auth-token:}") String authToken,
                              @Value("${app.whatsapp.webhook-url:}") String webhookUrl) {
        this.whatsapp = whatsapp;
        this.currentUser = currentUser;
        this.authToken = authToken;
        this.webhookUrl = webhookUrl;
    }

    /** GET /api/v1/whatsapp: si hay numero vinculado y a que numero escribir. */
    @GetMapping
    public ResponseEntity<Status> status() {
        return ResponseEntity.ok(whatsapp.status(currentUser.requireCurrentUser()));
    }

    /** POST /api/v1/whatsapp/link: un codigo para mandar desde WhatsApp (vale 15 minutos). */
    @PostMapping("/link")
    public ResponseEntity<Status> link() {
        return ResponseEntity.ok(whatsapp.newCode(currentUser.requireCurrentUser()));
    }

    /** DELETE /api/v1/whatsapp: desvincula el numero. */
    @DeleteMapping
    public ResponseEntity<Void> unlink() {
        whatsapp.unlink(currentUser.requireCurrentUser());
        return ResponseEntity.noContent().build();
    }

    /**
     * POST /api/v1/whatsapp/twilio: el webhook de Twilio. Responde TwiML con el
     * mensaje para la persona; Twilio lo entrega por WhatsApp.
     *
     * La firma se calcula sobre la URL publica que Twilio llamo (la de Vercel),
     * que no es la que ve el backend detras del proxy: por eso va configurada.
     */
    @PostMapping(value = "/twilio", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE,
            produces = MediaType.APPLICATION_XML_VALUE)
    public ResponseEntity<String> twilio(HttpServletRequest request,
                                         @RequestHeader(value = "X-Twilio-Signature", required = false) String signature) {
        if (authToken.isBlank() || webhookUrl.isBlank()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Map<String, String> params = new HashMap<>();
        request.getParameterMap().forEach((key, values) -> params.put(key, values.length == 0 ? "" : values[0]));
        if (!TwilioSignature.valid(authToken, webhookUrl, params, signature)) {
            log.warn("Mensaje de WhatsApp con firma invalida: se descarta.");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String from = params.getOrDefault("From", "").replaceFirst("^whatsapp:", "");
        String reply = whatsapp.handle(from, params.getOrDefault("Body", ""));
        return ResponseEntity.ok(twiml(reply));
    }

    static String twiml(String message) {
        String escaped = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Response><Message>" + escaped + "</Message></Response>";
    }

}
