package com.checkout.backend.subscription.engine;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SubscriptionDecisionRepository extends JpaRepository<SubscriptionDecision, Long> {

    Optional<SubscriptionDecision> findFirstByUserIdAndRunModeAndDecisionScopeOrderByCreatedAtDescIdDesc(Long userId,
            SubscriptionDecision.Mode mode, SubscriptionDecision.Scope scope);

    List<SubscriptionDecision> findByUserIdAndRunIdAndDecisionScope(Long userId, String runId, SubscriptionDecision.Scope scope);

    long countByRunModeAndDecisionScope(SubscriptionDecision.Mode mode, SubscriptionDecision.Scope scope);

    @Modifying
    @Query("DELETE FROM SubscriptionDecision d WHERE d.userId = :userId AND d.createdAt < :before")
    int deleteOlderThan(Long userId, LocalDateTime before);
}
