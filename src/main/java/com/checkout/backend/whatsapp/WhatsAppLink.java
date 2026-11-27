package com.checkout.backend.whatsapp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

/**
 * El numero de WhatsApp de un usuario. Mientras no se confirma, phone es null y
 * hay un codigo de vinculacion vigente: el usuario lo manda desde su WhatsApp, y
 * eso prueba que el numero es suyo sin que el backend tenga que mandar nada.
 */
@Entity
@Table(name = "whatsapp_links",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_whatsapp_links_user", columnNames = "user_id"),
                @UniqueConstraint(name = "uk_whatsapp_links_phone", columnNames = "phone"),
                @UniqueConstraint(name = "uk_whatsapp_links_code", columnNames = "link_code")})
@Getter
@Setter
@NoArgsConstructor
public class WhatsAppLink {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** E.164, como "+51999888777"; null hasta que se confirma. */
    @Column(name = "phone", length = 20)
    private String phone;

    @Column(name = "link_code", length = 12)
    private String linkCode;

    @Column(name = "code_expires_at")
    private LocalDateTime codeExpiresAt;

    /** Lo ultimo que se anoto por WhatsApp ("E12,I5"), para DESHACER. */
    @Column(name = "last_batch", length = 255)
    private String lastBatch;

    @Column(name = "last_batch_at")
    private LocalDateTime lastBatchAt;

    @Column(name = "linked_at")
    private LocalDateTime linkedAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

}
