package com.checkout.backend.social;

import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SavingsChallengeRepository extends JpaRepository<SavingsChallenge, Long> {

    /** Los retos donde participo o me invitaron (el que lo crea tambien es miembro). */
    @EntityGraph(attributePaths = "members")
    @Query("select distinct c from SavingsChallenge c join c.members m where m.userId = :userId order by c.endsOn desc")
    List<SavingsChallenge> findAllOf(@Param("userId") Long userId);

    long countByCreatorIdAndEndsOnGreaterThanEqual(Long creatorId, java.time.LocalDate today);
}
