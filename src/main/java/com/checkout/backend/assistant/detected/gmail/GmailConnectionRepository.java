package com.checkout.backend.assistant.detected.gmail;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface GmailConnectionRepository extends JpaRepository<GmailConnection, Long> {

    Optional<GmailConnection> findByUserId(Long userId);

    List<GmailConnection> findByStatus(GmailConnection.Status status);

    void deleteByUserId(Long userId);
}
