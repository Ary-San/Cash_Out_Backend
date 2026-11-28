package com.checkout.backend.assistant.detected;

import com.checkout.backend.user.model.User;

import com.checkout.backend.assistant.detected.DetectedDtos.DetectedResponse;
import com.checkout.backend.assistant.detected.DetectedDtos.IngestRequest;
import com.checkout.backend.assistant.detected.DetectedDtos.IngestResponse;
import com.checkout.backend.assistant.detected.DetectedDtos.NewTokenResponse;
import com.checkout.backend.assistant.detected.DetectedDtos.TokenStatusResponse;
import com.checkout.backend.assistant.dto.ConfirmDraftRequest;
import com.checkout.backend.assistant.dto.ConfirmDraftResponse;
import com.checkout.backend.user.service.CurrentUserProvider;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Registro automatico de pagos.
 *
 * POST /ingest es para las fuentes sin sesion (atajo de iPhone, correo reenviado): se
 * autentica con el token personal en X-Cashout-Token, no con el JWT. Lo demas es la bandeja
 * del usuario y la administracion de su token, con su sesion normal.
 */
@RestController
public class DetectedController {

    static final String TOKEN_HEADER = "X-Cashout-Token";

    private final IngestService ingest;
    private final DetectedService service;
    private final CurrentUserProvider currentUser;
    private final com.checkout.backend.user.service.ReauthenticationService reauthentication;

    public DetectedController(IngestService ingest, DetectedService service, CurrentUserProvider currentUser,
                              com.checkout.backend.user.service.ReauthenticationService reauthentication) {
        this.reauthentication = reauthentication;
        this.ingest = ingest;
        this.service = service;
        this.currentUser = currentUser;
    }

    @PostMapping("/ingest")
    public ResponseEntity<IngestResponse> ingest(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                                 @Valid @RequestBody IngestRequest request) {
        IngestResponse response = ingest.ingest(token, request);
        return ResponseEntity.status("CREATED".equals(response.result()) ? HttpStatus.CREATED : HttpStatus.OK)
                .body(response);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AutoRegistration autoRegistration;

    @GetMapping("/detected")
    public ResponseEntity<List<DetectedResponse>> pending() {
        var user = currentUser.requireCurrentUser();
        // Lo que quedo de antes (o un pago en dolares que ya tiene tipo de cambio) se registra solo; queda lo que hay que revisar.
        service.pending(user);
        if (autoRegistration != null) autoRegistration.registerPending(user);
        return ResponseEntity.ok(service.pending(user));
    }

    @PostMapping("/detected/{id}/confirm")
    public ResponseEntity<ConfirmDraftResponse> confirm(@PathVariable long id, @Valid @RequestBody ConfirmDraftRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.confirm(currentUser.requireCurrentUser(), id, request));
    }

    @PostMapping("/detected/{id}/discard")
    public ResponseEntity<Void> discard(@PathVariable long id) {
        service.discard(currentUser.requireCurrentUser(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/ingest-token")
    public ResponseEntity<TokenStatusResponse> tokenStatus() {
        return ResponseEntity.ok(service.tokenStatus(currentUser.requireCurrentUser()));
    }

    /**
     * Con verificacion en dos pasos pide tambien su codigo: el token del atajo
     * sigue anotando movimientos aunque se cambie la contrasena, asi que no se
     * puede crear con una sesion prestada.
     */
    @PostMapping("/ingest-token")
    public ResponseEntity<NewTokenResponse> newToken(@RequestBody(required = false) SecondFactor body) {
        User user = currentUser.requireCurrentUser();
        reauthentication.requireSecondFactor(user, "crear el token del atajo", body == null ? null : body.twoFactorCode());
        return ResponseEntity.status(HttpStatus.CREATED).body(service.newToken(user));
    }

    /** El codigo de la app autenticadora, si la cuenta tiene verificacion en dos pasos. */
    public record SecondFactor(String twoFactorCode) {
    }

    @DeleteMapping("/ingest-token")
    public ResponseEntity<Void> revokeToken() {
        service.revokeToken(currentUser.requireCurrentUser());
        return ResponseEntity.noContent().build();
    }
}
