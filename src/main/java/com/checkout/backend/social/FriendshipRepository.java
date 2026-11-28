package com.checkout.backend.social;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FriendshipRepository extends JpaRepository<Friendship, Long> {

    Optional<Friendship> findByUserLowAndUserHigh(Long userLow, Long userHigh);

    @Query("select f from Friendship f where f.userLow = :userId or f.userHigh = :userId order by f.updatedAt desc")
    List<Friendship> findAllOf(@Param("userId") Long userId);
}
