package com.checkout.backend.assistant.detected;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/**
 * El token personal con el que un atajo de iPhone o un correo reenviado avisan de un pago
 * sin sesion. Uno por usuario; solo se guarda su SHA-256, asi que perderlo obliga a crear otro.
 */
@Entity
@Table(name = "ingest_tokens",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_ingest_tokens_user", columnNames = "user_id"),
                @UniqueConstraint(name = "uk_ingest_tokens_hash", columnNames = "token_hash")})
@Getter
@Setter
@NoArgsConstructor
public class IngestToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "token_hash", nullable = false, length = 64)
    private String tokenHash;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;

    /** Identity is the primary key; two unsaved instances are only equal to themselves. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof IngestToken other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Constant on purpose: the hash must not change when the id is assigned on persist. */
    @Override
    public int hashCode() {
        return IngestToken.class.hashCode();
    }
}
