package com.checkout.backend.user.model;

import jakarta.persistence.*;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Size;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;

@Entity
@Table(
        name = "users",
        uniqueConstraints = @UniqueConstraint(name = "uk_users_email", columnNames = "email")
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Size(max = 120)
    @Column(nullable = false, length = 120)
    private String name;

    @NotBlank
    @Email
    @Size(max = 180)
    @Column(nullable = false, length = 180)
    private String email;

    /**
     * BCrypt hash. The plain password never reaches this entity. null en una
     * cuenta creada con Google: esa cuenta solo entra con Google.
     */
    @Column(name = "password_hash", length = 100)
    private String passwordHash;

    /** El "sub" de Google si la cuenta se enlazo con "Continuar con Google". */
    @Column(name = "google_subject", unique = true)
    private String googleSubject;

    /** Confirmo su correo con el enlace, o entro con Google, que ya lo confirmo. */
    @Column(name = "email_verified", nullable = false)
    @Builder.Default
    private boolean emailVerified = false;

    /**
     * Stored in the user_roles table. A user starts with ROLE USER and an
     * administrator can grant more.
     */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
            name = "user_roles",
            joinColumns = @JoinColumn(name = "user_id"),
            foreignKey = @ForeignKey(name = "fk_user_roles_user")
    )
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    @Builder.Default
    private Set<Role> roles = EnumSet.of(Role.USER);

    /**
     * Soft delete: deactivating a user must not destroy their financial history.
     *
     * The email stays unique across every status on purpose, so the address
     * keeps identifying the same account. Coming back is a reactivation, not a
     * new sign-up; registering again with a deactivated address is rejected and
     * that is the intended behaviour, not an oversight.
     */
    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    @Builder.Default
    private UserStatus status = UserStatus.ACTIVE;

    @Past
    @Column(name = "birth_date")
    private LocalDate birthDate;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** Cuando cambio la foto de perfil, en UTC; null si no tiene. Los bytes viven en UserAvatar. */
    @Column(name = "avatar_updated_at")
    private LocalDateTime avatarUpdatedAt;

    /**
     * Verificacion en dos pasos: el secreto TOTP cifrado con TOTP_KEY (nunca sale de
     * la base ni de TwoFactorCodes). Con secreto y sin enabledAt, la activacion quedo
     * a medio camino: se mostro el codigo QR pero no se confirmo el primer codigo.
     */
    @Column(name = "totp_secret")
    private String totpSecret;

    @Column(name = "totp_enabled_at")
    private LocalDateTime totpEnabledAt;

    /** El ultimo paso de 30 s aceptado: un codigo ya usado no sirve otra vez. */
    @Column(name = "totp_last_step")
    private Long totpLastStep;

    /** El codigo personal para que otros lo agreguen como amigo. Se crea la primera vez que se pide. */
    @Column(name = "friend_code", length = 8, unique = true)
    private String friendCode;

    /** Si los amigos pueden ver su tarjeta social (fichas ganadas, racha, insignias y juegos). */
    @Column(name = "social_visible", nullable = false)
    @Builder.Default
    private boolean socialVisible = true;

    /** Identity is the primary key; two unsaved instances are only equal to themselves. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof User other)) return false;
        return id != null && id.equals(other.id);
    }

    /** Constant on purpose: the hash must not change when the id is assigned on persist. */
    @Override
    public int hashCode() {
        return User.class.hashCode();
    }

    /** Para UserResponse: creada con Google, sin contrasena; la web no ofrece cambiarla. */
    public boolean getGoogleOnly() {
        return passwordHash == null;
    }

    public boolean getGoogleLinked() {
        return googleSubject != null;
    }

    /** Para UserResponse: si al entrar pide el codigo de la app autenticadora. */
    public boolean getTwoFactorEnabled() {
        return totpEnabledAt != null;
    }

}
