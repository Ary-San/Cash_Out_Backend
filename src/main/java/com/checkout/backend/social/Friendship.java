package com.checkout.backend.social;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Una pareja de usuarios: solicitud pendiente, amistad o bloqueo. Siempre con
 * userLow < userHigh, asi A-B y B-A son la misma fila.
 */
@Entity
@Table(name = "friendships", uniqueConstraints = @UniqueConstraint(name = "uk_friendships_pair", columnNames = {"user_low", "user_high"}))
@Getter
@Setter
@NoArgsConstructor
public class Friendship {

    public enum Status { PENDING, ACCEPTED, BLOCKED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_low", nullable = false)
    private Long userLow;

    @Column(name = "user_high", nullable = false)
    private Long userHigh;

    /** Quien mando la solicitud (PENDING) o quien bloqueo (BLOCKED). */
    @Column(name = "actor_id", nullable = false)
    private Long actorId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /** El otro de la pareja, visto desde userId. */
    public Long other(Long userId) {
        return userLow.equals(userId) ? userHigh : userLow;
    }
}
