package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.user.service.CurrentUserProvider;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Conectar el Gmail para leer los correos de consumo del banco.
 *
 * GET /gmail/callback es publico: Google redirige ahi el navegador del usuario sin el JWT;
 * el "state" firmado dice de quien es el permiso.
 */
@RestController
@RequestMapping("/gmail")
public class GmailController {

    private final GmailService service;
    private final CurrentUserProvider currentUser;

    public GmailController(GmailService service, CurrentUserProvider currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<GmailService.Status> status() {
        return ResponseEntity.ok(service.status(currentUser.requireCurrentUser()));
    }

    /** La direccion de Google a la que el frontend manda al usuario para dar el permiso. */
    @PostMapping("/connect")
    public ResponseEntity<Map<String, String>> connect() {
        return ResponseEntity.ok(Map.of("url", service.connectUrl(currentUser.requireCurrentUser())));
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code,
                                         @RequestParam(required = false) String state,
                                         @RequestParam(required = false) String error) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(service.callback(code, state, error))).build();
    }

    /** Lee los correos del banco del mes en curso; again=true devuelve tambien lo descartado del mes. */
    @PostMapping("/scan")
    public ResponseEntity<GmailService.ScanResult> scanMonth(@RequestParam(defaultValue = "false") boolean again) {
        return ResponseEntity.ok(service.scanMonth(currentUser.requireCurrentUser(), again));
    }

    @DeleteMapping
    public ResponseEntity<Void> disconnect() {
        service.disconnect(currentUser.requireCurrentUser());
        return ResponseEntity.noContent().build();
    }
}
