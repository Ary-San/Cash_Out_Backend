package com.checkout.backend.user.twofactor;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Un codigo de recuperacion de la verificacion en dos pasos: solo su hash.
 *
 * TwoFactorCodes lo lee y lo escribe con SQL; la entidad existe para que el
 * esquema lo valide (ddl-auto=validate contra V18) y para que las pruebas, que
 * crean el esquema desde las entidades, tengan la tabla.
 */
@Entity
@Table(name = "totp_recovery_codes", indexes = @Index(name = "idx_totp_recovery_codes_user", columnList = "user_id"))
@Getter
@Setter
@NoArgsConstructor
public class TotpRecoveryCode {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "code_hash", nullable = false, length = 64)
    private String codeHash;

    @Column(name = "used_at")
    private LocalDateTime usedAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

}
