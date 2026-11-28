package com.checkout.backend.assistant.detected;

import com.checkout.backend.assistant.detected.DetectedMovement.Source;
import com.checkout.backend.assistant.detected.DetectedMovement.Status;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface DetectedMovementRepository extends JpaRepository<DetectedMovement, Long> {

    Optional<DetectedMovement> findByUserIdAndSourceAndFingerprint(Long userId, Source source, String fingerprint);

    Optional<DetectedMovement> findByIdAndUserId(Long id, Long userId);

    /** "Volver a revisar el mes": los descartados de una fuente desde una fecha, para leerlos de nuevo. */
    @Transactional
    @Modifying
    @Query("""
            delete from DetectedMovement d
            where d.userId = :userId and d.source = :source and d.occurredAt >= :since
              and d.status = com.checkout.backend.assistant.detected.DetectedMovement.Status.DISCARDED
            """)
    int deleteDiscardedSince(@Param("userId") Long userId, @Param("source") Source source, @Param("since") LocalDateTime since);

    /** "Volver a revisar": los avisos pendientes que quedaron con una descripcion generica, para leerlos mejor. */
    @Transactional
    @Modifying
    @Query("""
            delete from DetectedMovement d
            where d.userId = :userId and d.source = :source and d.occurredAt >= :since and d.description = :description
              and d.status = com.checkout.backend.assistant.detected.DetectedMovement.Status.PENDING
            """)
    int deletePendingGenericSince(@Param("userId") Long userId, @Param("source") Source source,
                                  @Param("description") String description, @Param("since") LocalDateTime since);

    List<DetectedMovement> findByUserIdAndStatusInOrderByOccurredAtDesc(Long userId, Collection<Status> statuses);

    /**
     * Capa 2: avisos de otra fuente con el mismo monto en una ventana de tiempo, que todavia no
     * absorbieron a nadie (emparejamiento uno a uno: dos taxis iguales siguen siendo dos gastos).
     */
    @Query("""
            select d from DetectedMovement d
            where d.userId = :userId and d.source <> :source and d.amount = :amount
              and d.occurredAt between :from and :to
              and d.status in (com.checkout.backend.assistant.detected.DetectedMovement.Status.PENDING,
                               com.checkout.backend.assistant.detected.DetectedMovement.Status.CONFIRMED)
              and d.alsoFrom is null
            """)
    List<DetectedMovement> findPairCandidates(@Param("userId") Long userId, @Param("source") Source source,
                                              @Param("amount") BigDecimal amount, @Param("from") LocalDateTime from,
                                              @Param("to") LocalDateTime to);
}
