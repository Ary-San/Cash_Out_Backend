package com.checkout.backend.assistant.detected.gmail;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/** La conexion de un usuario con su Gmail, para leer los correos de consumo de su banco. */
@Entity
@Table(name = "gmail_connections",
        uniqueConstraints = @UniqueConstraint(name = "uk_gmail_connections_user", columnNames = "user_id"))
@Getter
@Setter
@NoArgsConstructor
public class GmailConnection {

    /** EXPIRED: Google ya no acepta el permiso (en modo de prueba vence a los 7 dias); hay que reconectar. */
    public enum Status { ACTIVE, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** La cuenta de Gmail conectada, para mostrarla en Perfil. */
    @Column(nullable = false, length = 255)
    private String email;

    /** El refresh token de Google, cifrado con TokenCipher. Nunca sale del backend. */
    @Column(name = "refresh_token", nullable = false, length = 1024)
    private String refreshToken;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    /** Hasta donde se leyo: la siguiente lectura pide solo lo posterior. */
    @Column(name = "last_checked_at")
    private LocalDateTime lastCheckedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /** Identity is the primary key; two unsaved instances are only equal to themselves. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof GmailConnection other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Constant on purpose: the hash must not change when the id is assigned on persist. */
    @Override
    public int hashCode() {
        return GmailConnection.class.hashCode();
    }
}
