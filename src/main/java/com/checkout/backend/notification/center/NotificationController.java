package com.checkout.backend.notification.center;

import com.checkout.backend.user.service.CurrentUserProvider;
import com.checkout.backend.web.PageResponse;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** El centro de avisos de la cuenta propia. */
@RestController
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationService notifications;
    private final CurrentUserProvider currentUser;

    public NotificationController(NotificationService notifications, CurrentUserProvider currentUser) {
        this.notifications = notifications;
        this.currentUser = currentUser;
    }

    /** Del mas nuevo al mas viejo. */
    @GetMapping
    public ResponseEntity<PageResponse<NotificationService.NotificationResponse>> list(
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(notifications.list(currentUser.requireCurrentUser(), page, size));
    }

    /** Lo que muestra el globito de la campanita; se consulta seguido, por eso aparte y liviano. */
    @GetMapping("/unread-count")
    public ResponseEntity<Map<String, Long>> unread() {
        return ResponseEntity.ok(Map.of("unread", notifications.unread(currentUser.requireCurrentUser())));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<Void> read(@PathVariable long id) {
        notifications.markRead(currentUser.requireCurrentUser(), id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/read-all")
    public ResponseEntity<Map<String, Integer>> readAll() {
        return ResponseEntity.ok(Map.of("read", notifications.markAllRead(currentUser.requireCurrentUser())));
    }

}
