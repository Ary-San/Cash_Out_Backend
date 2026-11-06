package com.checkout.backend.assistant.detected;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IngestTokenRepository extends JpaRepository<IngestToken, Long> {

    Optional<IngestToken> findByUserId(Long userId);

    /**
     * El token del aviso, bloqueado: dos avisos simultaneos del mismo usuario (el atajo y el
     * correo del mismo pago) se emparejan uno despues del otro y no crean dos movimientos.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from IngestToken t where t.tokenHash = :hash")
    Optional<IngestToken> findByTokenHashForUpdate(@Param("hash") String hash);

    void deleteByUserId(Long userId);
}
