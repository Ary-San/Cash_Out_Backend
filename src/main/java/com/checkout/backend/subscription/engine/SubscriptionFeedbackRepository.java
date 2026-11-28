package com.checkout.backend.subscription.engine;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SubscriptionFeedbackRepository extends JpaRepository<SubscriptionFeedback, Long> {

    List<SubscriptionFeedback> findByUserId(Long userId);
}
