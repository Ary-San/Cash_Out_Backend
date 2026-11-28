package com.checkout.backend.notification.center;

import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.user.model.User;
import com.checkout.backend.web.PageResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * El centro de avisos: lo que la app le cuenta a la persona dentro de la app
 * (la campanita). Es la base de los avisos de las olas siguientes: presupuestos,
 * invitaciones, deudas, suscripciones y desafios.
 *
 * Por que dentro de la app y no solo por correo: el push de verdad necesita un
 * build propio (Expo Go no lo recibe en Android), y el correo se pierde entre
 * promociones. La campanita esta siempre a mano.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    static final int MAX_PAGE = 50;

    private final NotificationRepository notifications;
    private final com.checkout.backend.notification.push.PushService push;
    private final Clock clock;

    public NotificationService(NotificationRepository notifications, com.checkout.backend.notification.push.PushService push, Clock clock) {
        this.notifications = notifications;
        this.push = push;
        this.clock = clock;
    }

    /** Lo que ve el front. Las horas van con su desfase: el servidor puede estar en UTC. */
    public record NotificationResponse(Long id, Notification.Type type, String title, String body, String link,
                                       boolean read, OffsetDateTime createdAt) {
    }

    /**
     * Deja un aviso. Con dedupeKey, uno igual ya existente no se repite.
     *
     * En su propia transaccion: lo llaman tambien los listeners que corren despues
     * del commit (meta cumplida, orden ejecutada), donde ya no hay una abierta, y un
     * aviso que falla no debe deshacer lo que lo provoco.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void notify(long userId, Notification.Type type, String title, String body, String link, String dedupeKey) {
        if (dedupeKey != null && notifications.existsByUserIdAndDedupeKey(userId, dedupeKey)) {
            return;
        }
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setType(type);
        notification.setTitle(clip(title, 120));
        notification.setBody(clip(body, 500));
        notification.setLink(link);
        notification.setDedupeKey(dedupeKey);
        notification.setCreatedAt(LocalDateTime.now(clock));
        try {
            notifications.saveAndFlush(notification);
            // Tambien a la barra del celular (si tiene la app instalada y la sesion abierta).
            push.send(userId, notification.getTitle(), notification.getBody(), link);
        } catch (DataIntegrityViolationException e) {
            // Dos avisos iguales a la vez: el UNIQUE se quedo con uno, que es lo que se queria.
            log.debug("Aviso repetido {} del usuario {}: se ignora", dedupeKey, userId);
        }
    }

    @Transactional(readOnly = true)
    public PageResponse<NotificationResponse> list(User user, int page, int size) {
        return PageResponse.of(notifications
                .findByUserIdOrderByCreatedAtDescIdDesc(user.getId(), PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), MAX_PAGE)))
                .map(NotificationService::toResponse));
    }

    @Transactional(readOnly = true)
    public long unread(User user) {
        return notifications.countByUserIdAndReadAtIsNull(user.getId());
    }

    @Transactional
    public void markRead(User user, long id) {
        Notification notification = notifications.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Aviso", id));
        if (notification.getReadAt() == null) {
            notification.setReadAt(LocalDateTime.now(clock));
        }
    }

    @Transactional
    public int markAllRead(User user) {
        return notifications.markAllRead(user.getId(), LocalDateTime.now(clock));
    }

    private static NotificationResponse toResponse(Notification n) {
        return new NotificationResponse(n.getId(), n.getType(), n.getTitle(), n.getBody(), n.getLink(), n.getReadAt() != null,
                n.getCreatedAt().atZone(ZoneId.systemDefault()).toOffsetDateTime());
    }

    private static String clip(String text, int max) {
        return text == null ? "" : text.length() > max ? text.substring(0, max - 1) + "…" : text;
    }

}
