package com.checkout.backend.social;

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

/** Un desafio de ¿Sube o baja?: los dos juegan los mismos casos, cada uno cuando pueda. */
@Entity
@Table(name = "updown_challenges")
@Getter
@Setter
@NoArgsConstructor
public class UpDownChallenge {

    public enum Status { PENDING, DONE, DECLINED, EXPIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "challenger_id", nullable = false)
    private Long challengerId;

    @Column(name = "opponent_id", nullable = false)
    private Long opponentId;

    /** Los ids de los casos, en orden, separados por comas. */
    @Column(name = "case_ids", nullable = false, length = 120)
    private String caseIds;

    /** UP, FLAT o DOWN por caso, separados por comas; null hasta que juega. */
    @Column(name = "challenger_answers", length = 60)
    private String challengerAnswers;

    @Column(name = "opponent_answers", length = 60)
    private String opponentAnswers;

    @Column(name = "challenger_score")
    private Integer challengerScore;

    @Column(name = "opponent_score")
    private Integer opponentScore;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
