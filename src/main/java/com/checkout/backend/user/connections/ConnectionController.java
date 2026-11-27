package com.checkout.backend.user.connections;

import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.user.service.CurrentUserProvider;
import java.util.List;
import java.util.Locale;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Los accesos que no son sesiones (WhatsApp, atajo, Gmail), para verlos y quitarlos desde un solo lugar. */
@RestController
@RequestMapping("/users/me/connections")
public class ConnectionController {

    private final ConnectionService connections;
    private final CurrentUserProvider currentUser;

    public ConnectionController(ConnectionService connections, CurrentUserProvider currentUser) {
        this.connections = connections;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<List<ConnectionService.Connection>> list() {
        return ResponseEntity.ok(connections.list(currentUser.requireCurrentUser()));
    }

    @DeleteMapping("/{kind}")
    public ResponseEntity<Void> close(@PathVariable String kind) {
        ConnectionService.Kind parsed;
        try {
            parsed = ConnectionService.Kind.valueOf(kind.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException("Conexión", kind);
        }
        connections.close(currentUser.requireCurrentUser(), parsed);
        return ResponseEntity.noContent().build();
    }

}
