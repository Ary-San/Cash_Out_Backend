package com.checkout.backend.assistant.detected.gmail;

import com.checkout.backend.user.service.CurrentUserProvider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.net.URI;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Conectar el Gmail para leer los correos de consumo del banco.
 *
 * GET /gmail/callback es publico: Google redirige ahi el navegador del usuario sin el JWT,
 * asi que no guarda el permiso, solo deja un ticket. Quien lo guarda es POST /gmail/confirm,
 * que si pide sesion y comprueba que la confirma el mismo usuario que lo pidio.
 */
@RestController
@RequestMapping("/gmail")
public class GmailController {

    private final GmailService service;
    private final com.checkout.backend.user.service.ReauthenticationService reauthentication;
    private final CurrentUserProvider currentUser;

    public GmailController(GmailService service, CurrentUserProvider currentUser,
                           com.checkout.backend.user.service.ReauthenticationService reauthentication) {
        this.reauthentication = reauthentication;
        this.service = service;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<GmailService.Status> status() {
        return ResponseEntity.ok(service.status(currentUser.requireCurrentUser()));
    }

    /** La direccion de Google a la que el frontend manda al usuario para dar el permiso. */
    @PostMapping("/connect")
    public ResponseEntity<Map<String, String>> connect(@RequestBody(required = false) ConnectRequest request) {
        var user = currentUser.requireCurrentUser();
        // Con verificacion en dos pasos, tambien su codigo: un correo conectado anota movimientos solo.
        reauthentication.requireSecondFactor(user, "conectar Gmail", request == null ? null : request.twoFactorCode());
        String returnTo = request == null ? null : request.returnTo();
        return ResponseEntity.ok(Map.of("url", service.connectUrl(user, returnTo)));
    }

    /**
     * @param returnTo      solo la app: a donde vuelve el permiso (ver GmailReturnTargets)
     * @param twoFactorCode el codigo de la app autenticadora, si la cuenta lo tiene activado
     */
    public record ConnectRequest(String returnTo, String twoFactorCode) {
    }

    @GetMapping("/callback")
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code,
                                         @RequestParam(required = false) String state,
                                         @RequestParam(required = false) String error) {
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(service.callback(code, state, error))).build();
    }

    /**
     * POST /api/v1/gmail/confirm: cierra la conexion que dejo abierta el callback.
     *
     * Hace falta porque la vuelta de Google no trae sesion: el permiso solo se
     * guarda cuando lo confirma, ya autenticado, el mismo usuario que lo pidio.
     *
     * @param request el ticket que la web recibio en ?ticket=
     */
    @PostMapping("/confirm")
    public ResponseEntity<GmailService.Status> confirm(@Valid @RequestBody ConfirmRequest request) {
        return ResponseEntity.ok(service.confirm(currentUser.requireCurrentUser(), request.ticket()));
    }

    public record ConfirmRequest(@NotBlank(message = "Falta el ticket de la conexion.") String ticket) {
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
