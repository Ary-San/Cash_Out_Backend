package com.checkout.backend.notification.push;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PushTokenRepository extends JpaRepository<PushToken, Long> {

    Optional<PushToken> findByToken(String token);

    /**
     * Los tokens de los celulares cuya sesion sigue viva: una sesion cerrada desde
     * Perfil, al salir o al bloquear la cuenta ya no recibe avisos.
     */
    @Query("""
            select p.token from PushToken p where p.userId = :userId and exists (
              select 1 from RefreshToken r where r.user.id = p.userId and r.sessionId = p.sessionId
                and r.revokedAt is null and r.expiresAt > :now)
            """)
    List<String> findLiveTokens(@Param("userId") Long userId, @Param("now") LocalDateTime now);

    @Transactional
    @Modifying
    @Query("delete from PushToken p where p.token in :tokens")
    int deleteTokens(@Param("tokens") Collection<String> tokens);

    @Transactional
    @Modifying
    @Query("delete from PushToken p where p.userId = :userId and p.token = :token")
    int deleteOwn(@Param("userId") Long userId, @Param("token") String token);
}
