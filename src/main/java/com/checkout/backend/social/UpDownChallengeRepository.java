package com.checkout.backend.social;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UpDownChallengeRepository extends JpaRepository<UpDownChallenge, Long> {

    @Query("select c from UpDownChallenge c where c.challengerId = :userId or c.opponentId = :userId order by c.createdAt desc")
    List<UpDownChallenge> findAllOf(@Param("userId") Long userId);

    long countByChallengerIdAndStatus(Long challengerId, UpDownChallenge.Status status);
}
