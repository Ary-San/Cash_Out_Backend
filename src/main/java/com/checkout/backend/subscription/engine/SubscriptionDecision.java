package com.checkout.backend.subscription.engine;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Una decision del motor: de un correo (que clase, que paso con el) o de una relacion
 * (puntaje, confianza, si se creo). Sirve para el modo sombra y para medir.
 */
@Entity
@Table(name = "subscription_decisions")
@Getter
@Setter
@NoArgsConstructor
public class SubscriptionDecision {

    public enum Mode { SHADOW, SIE }

    public enum Scope { EMAIL, ENTITY }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "run_id", nullable = false, length = 36)
    private String runId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "run_mode", nullable = false, length = 8)
    private Mode runMode;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "decision_scope", nullable = false, length = 8)
    private Scope decisionScope;

    @Column(name = "message_id", length = 64)
    private String messageId;

    @Column(name = "entity_key", length = 80)
    private String entityKey;

    @Column(length = 80)
    private String service;

    @Column(length = 32)
    private String classification;

    @Column
    private Integer score;

    @Column(name = "confidence_level", length = 8)
    private String confidenceLevel;

    /** EMAIL: CLAUDE, RULE, CACHE, UNREAD. ENTITY: CONFIRMED, PROBABLE, EXCLUDED, INSUFFICIENT. */
    @Column(nullable = false, length = 16)
    private String outcome;

    /** El porque y las pruebas (tipo y cita corta), en JSON. */
    @Column(length = 2000)
    private String detail;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
