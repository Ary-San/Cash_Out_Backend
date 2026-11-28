package com.checkout.backend.assistant.classifier;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MerchantNameRepository extends JpaRepository<MerchantName, Long> {

    Optional<MerchantName> findByMerchantKey(String merchantKey);
}
