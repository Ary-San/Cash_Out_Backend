package com.checkout.backend.subscription.engine;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Una correccion de la persona. Vale para su cuenta (esa relacion no se vuelve a
 * sugerir, o queda confirmada) y para medir el motor; no cambia las reglas de nadie mas.
 */
@Entity
@Table(name = "subscription_feedback")
@Getter
@Setter
@NoArgsConstructor
public class SubscriptionFeedback {

    public enum Verdict { IS_SUBSCRIPTION, ONE_TIME, NOT_SURE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "subscription_id")
    private Long subscriptionId;

    @Column(name = "entity_key", nullable = false, length = 80)
    private String entityKey;

    @Column(length = 80)
    private String merchant;

    /** Lo que el motor habia dicho, como "SIE HIGH 85 SUBSCRIPTION" o "LEGACY". */
    @Column(name = "previous_label", length = 80)
    private String previousLabel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Verdict verdict;

    @Column(length = 4000)
    private String evidence;

    @Column(name = "message_ids", length = 1000)
    private String messageIds;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
