package com.checkout.backend.ai.recap;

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

/** El texto de "Tu mes en Cash-Out" de un mes, ya escrito por Claude. Las cifras no se guardan: se recalculan. */
@Entity
@Table(name = "monthly_recaps", uniqueConstraints = @UniqueConstraint(name = "uk_monthly_recaps", columnNames = {"user_id", "recap_month"}))
@Getter
@Setter
@NoArgsConstructor
public class MonthlyRecap {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** YYYY-MM. */
    @Column(name = "recap_month", nullable = false, length = 7)
    private String month;

    @Column(nullable = false, length = 120)
    private String headline;

    /** Los parrafos, separados por una linea en blanco. */
    @Column(nullable = false, length = 2000)
    private String body;

    @Column(nullable = false, length = 300)
    private String tip;

    @Column(name = "generated_at", nullable = false)
    private LocalDateTime generatedAt;
}
