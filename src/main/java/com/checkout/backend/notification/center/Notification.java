package com.checkout.backend.notification.center;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Un aviso del centro de avisos (la campanita). */
@Entity
@Table(name = "notifications",
        uniqueConstraints = @UniqueConstraint(name = "uk_notifications_dedupe", columnNames = {"user_id", "dedupe_key"}),
        indexes = @Index(name = "idx_notifications_user", columnList = "user_id, created_at"))
@Getter
@Setter
@NoArgsConstructor
public class Notification {

    /** De que se trata: define el icono en los fronts. */
    public enum Type { BUDGET, SECURITY, GOAL, ORDER, SOCIAL, GENERAL }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private Type type;

    @Column(nullable = false, length = 120)
    private String title;

    @Column(nullable = false, length = 500)
    private String body;

    /** A donde lleva al tocarlo (una ruta de la app, como "/metas"); null si a ningun lado. */
    @Column(length = 255)
    private String link;

    /** Para no repetir el mismo aviso ("budget:FOOD:2026-11:80"); null si cada uno es distinto. */
    @Column(name = "dedupe_key", length = 120)
    private String dedupeKey;

    @Column(name = "read_at")
    private LocalDateTime readAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

}
