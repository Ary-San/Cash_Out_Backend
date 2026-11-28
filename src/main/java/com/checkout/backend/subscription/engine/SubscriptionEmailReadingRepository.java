package com.checkout.backend.subscription.engine;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SubscriptionEmailReadingRepository extends JpaRepository<SubscriptionEmailReading, Long> {

    List<SubscriptionEmailReading> findByUserIdAndMessageIdIn(Long userId, Collection<String> messageIds);

    List<SubscriptionEmailReading> findByUserIdAndMailDateGreaterThanEqual(Long userId, LocalDate since);

    @Modifying
    @Query("DELETE FROM SubscriptionEmailReading r WHERE r.userId = :userId AND r.mailDate < :before")
    int deleteOlderThan(Long userId, LocalDate before);
}
