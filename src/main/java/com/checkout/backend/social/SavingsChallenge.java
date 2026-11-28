package com.checkout.backend.social;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Un reto de ahorro entre amigos ("S/ 200 en diciembre"), con sus participantes. */
@Entity
@Table(name = "savings_challenges")
@Getter
@Setter
@NoArgsConstructor
public class SavingsChallenge {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "creator_id", nullable = false)
    private Long creatorId;

    @Column(nullable = false, length = 80)
    private String title;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal target;

    @Column(name = "starts_on", nullable = false)
    private LocalDate startsOn;

    @Column(name = "ends_on", nullable = false)
    private LocalDate endsOn;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "challenge_id", nullable = false)
    @OrderBy("id")
    private List<Member> members = new ArrayList<>();

    /** Un participante: invitado, acepto o rechazo; completedAt cuando llego a la meta. */
    @Entity
    @Table(name = "savings_challenge_members")
    @Getter
    @Setter
    @NoArgsConstructor
    public static class Member {

        public enum Status { INVITED, ACCEPTED, DECLINED }

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;

        @Column(name = "user_id", nullable = false)
        private Long userId;

        @Enumerated(EnumType.STRING)
        @Column(nullable = false, length = 10)
        private Status status;

        @Column(name = "completed_at")
        private LocalDateTime completedAt;
    }
}
