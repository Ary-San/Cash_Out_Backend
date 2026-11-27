package com.checkout.backend.token_wallet.refresh_token.model;

import com.checkout.backend.user.model.User;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "refresh_tokens",
        uniqueConstraints = @UniqueConstraint(name = "uk_refresh_tokens_hash", columnNames = "token_hash"),
        indexes = {@Index(name = "idx_refresh_tokens_user", columnList = "user_id"),
                @Index(name = "idx_refresh_tokens_session", columnList = "session_id")}
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotNull
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false,
            foreignKey = @ForeignKey(name = "fk_refresh_tokens_user"))
    private User user;

    /** Only the hash is stored, never the token itself. */
    @NotBlank
    @Column(name = "token_hash", nullable = false, length = 255)
    private String tokenHash;

    @NotNull
    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    /** Null while the session is alive. Set on logout or revocation. */
    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * La sesion a la que pertenece: un inicio de sesion. Se conserva al rotar el
     * token, asi una sesion es una sola fila viva aunque se renueve cada pocos minutos.
     * Null en los tokens de antes de V19.
     */
    @Column(name = "session_id", length = 36)
    private String sessionId;

    /** "Chrome en Windows", "App Cash-Out en Android (Pixel 7)": para reconocerla. */
    @Column(name = "device", length = 120)
    private String device;

    /** La IP de la ultima renovacion; se muestra tapada a medias. */
    @Column(name = "ip_address", length = 64)
    private String ipAddress;

    /** Lugar aproximado por la IP ("Miraflores, Lima"), o null si no se supo. */
    @Column(name = "location", length = 120)
    private String location;

    /** Cuando se inicio la sesion (el primer token de la cadena). */
    @Column(name = "session_started_at")
    private LocalDateTime sessionStartedAt;

    /** La ultima vez que la sesion se renovo, que es la ultima vez que se uso. */
    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;

    public boolean isActive() {
        return revokedAt == null && expiresAt.isAfter(LocalDateTime.now());
    }

    /** Identity is the primary key; two unsaved instances are only equal to themselves. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RefreshToken other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Constant on purpose: the hash must not change when the id is assigned on persist. */
    @Override
    public int hashCode() {
        return RefreshToken.class.hashCode();
    }
}
