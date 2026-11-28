package com.checkout.backend.subscription.engine;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** La lectura ya verificada de un correo (en JSON), para no volver a mandarlo a Claude. Sin el texto del correo. */
@Entity
@Table(name = "subscription_email_readings",
        uniqueConstraints = @UniqueConstraint(name = "uk_subscription_readings_message", columnNames = {"user_id", "message_id"}))
@Getter
@Setter
@NoArgsConstructor
public class SubscriptionEmailReading {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "message_id", nullable = false, length = 64)
    private String messageId;

    @Column(name = "mail_date", nullable = false)
    private LocalDate mailDate;

    @Column(nullable = false, length = 4000)
    private String reading;

    @Column(name = "read_at", nullable = false)
    private LocalDateTime readAt;
}
