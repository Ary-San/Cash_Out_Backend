package com.checkout.backend.subscription;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {

    List<Subscription> findByUserIdOrderByServiceAsc(Long userId);

    Optional<Subscription> findByUserIdAndServiceKey(Long userId, String serviceKey);

    Optional<Subscription> findByIdAndUserId(Long id, Long userId);

    /** Para el aviso de 3 dias antes. */
    List<Subscription> findByStatusAndNextExpectedDateAndDismissedFalse(Subscription.Status status, LocalDate next);
}
