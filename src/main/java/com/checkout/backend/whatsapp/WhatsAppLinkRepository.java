package com.checkout.backend.whatsapp;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WhatsAppLinkRepository extends JpaRepository<WhatsAppLink, Long> {

    Optional<WhatsAppLink> findByUserId(Long userId);

    Optional<WhatsAppLink> findByPhone(String phone);

    Optional<WhatsAppLink> findByLinkCode(String linkCode);

    void deleteByUserId(Long userId);

}
