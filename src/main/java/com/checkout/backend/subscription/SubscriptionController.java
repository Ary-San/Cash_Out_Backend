package com.checkout.backend.subscription;

import com.checkout.backend.subscription.engine.SieReports;
import com.checkout.backend.subscription.engine.SubscriptionFeedback;
import com.checkout.backend.user.service.CurrentUserProvider;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Las suscripciones de la cuenta propia. */
@RestController
@RequestMapping("/subscriptions")
public class SubscriptionController {

    private final SubscriptionService subscriptions;
    private final SieReports reports;
    private final CurrentUserProvider currentUser;

    public SubscriptionController(SubscriptionService subscriptions, SieReports reports, CurrentUserProvider currentUser) {
        this.subscriptions = subscriptions;
        this.reports = reports;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<SubscriptionService.ListView> list() {
        return ResponseEntity.ok(subscriptions.list(currentUser.requireCurrentUser()));
    }

    /** "Buscar mis suscripciones" en Gmail (3, 6 o 12 meses). Solo a pedido. */
    @PostMapping("/scan")
    public ResponseEntity<SubscriptionService.ScanResult> scan(@RequestParam(defaultValue = "12") int months) {
        return ResponseEntity.ok(subscriptions.scanEmail(currentUser.requireCurrentUser(), months));
    }

    /** "Ya la cancelé". */
    @PostMapping("/{id}/cancelled")
    public ResponseEntity<SubscriptionService.SubscriptionView> cancelled(@PathVariable Long id) {
        return ResponseEntity.ok(subscriptions.markCancelled(currentUser.requireCurrentUser(), id));
    }

    /** "No es una suscripción" (lo usa la app del celular): se guarda como compra única. */
    @PostMapping("/{id}/dismiss")
    public ResponseEntity<Void> dismiss(@PathVariable Long id) {
        subscriptions.dismiss(currentUser.requireCurrentUser(), id);
        return ResponseEntity.noContent().build();
    }

    public record FeedbackRequest(@NotNull SubscriptionFeedback.Verdict verdict) {
    }

    /** "Es una suscripción", "Es una compra única" o "No estoy seguro". Sin cuerpo de respuesta si quedó escondida. */
    @PostMapping("/{id}/feedback")
    public ResponseEntity<SubscriptionService.SubscriptionView> feedback(@PathVariable Long id, @Valid @RequestBody FeedbackRequest request) {
        SubscriptionService.SubscriptionView view = subscriptions.feedback(currentUser.requireCurrentUser(), id, request.verdict());
        return view == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(view);
    }

    /** Lo que el motor nuevo haría (modo sombra) o hizo frente al sistema anterior, en la última búsqueda. */
    @GetMapping("/engine/comparison")
    public ResponseEntity<SieReports.Comparison> comparison() {
        return ResponseEntity.ok(subscriptions.compare(currentUser.requireCurrentUser()));
    }

    /** Métricas a partir de las correcciones de la gente (solo administración). */
    @GetMapping("/engine/quality")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<SieReports.Quality> quality() {
        return ResponseEntity.ok(reports.quality());
    }
}
