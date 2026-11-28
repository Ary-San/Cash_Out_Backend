package com.checkout.backend.social;

import com.checkout.backend.notification.center.Notification;
import com.checkout.backend.notification.center.NotificationService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las insignias se revisan al mirar una tarjeta (la propia o la de un amigo): lo
 * que ya se cumplio y no estaba guardado se guarda y avisa en la campanita. Asi no
 * hay que tocar cada lugar donde se anota un gasto, se gana una carrera, etc.
 */
@Service
public class BadgeService {

    private static final Logger log = LoggerFactory.getLogger(BadgeService.class);

    private final UserBadgeRepository badges;
    private final SocialStats stats;
    private final FriendshipRepository friendships;
    private final NotificationService notifications;
    private final Clock clock;

    public BadgeService(UserBadgeRepository badges, SocialStats stats, FriendshipRepository friendships,
                        NotificationService notifications, Clock clock) {
        this.badges = badges;
        this.stats = stats;
        this.friendships = friendships;
        this.notifications = notifications;
        this.clock = clock;
    }

    public record BadgeResponse(Badge key, String title, String description, LocalDateTime earnedAt) {
    }

    /** Guarda las que ya se ganaron y devuelve todas, en el orden en que se ganaron. */
    @Transactional
    public List<BadgeResponse> refresh(long userId, TreeSet<LocalDate> days) {
        Set<Badge> owned = EnumSet.noneOf(Badge.class);
        badges.findByUserIdOrderByEarnedAtAscIdAsc(userId).forEach(b -> owned.add(b.getBadge()));
        Set<Badge> earned = earnedNow(userId, days);
        earned.removeAll(owned);
        LocalDateTime now = LocalDateTime.now(clock);
        for (Badge badge : earned) {
            UserBadge row = new UserBadge();
            row.setUserId(userId);
            row.setBadge(badge);
            row.setEarnedAt(now);
            badges.save(row);
            try {
                notifications.notify(userId, Notification.Type.SOCIAL, "Ganaste la insignia «" + badge.title() + "»",
                        badge.description(), "/amigos", "badge:" + badge.name());
            } catch (RuntimeException e) {
                log.warn("No se pudo avisar la insignia {} al usuario {}: {}", badge, userId, e.getMessage());
            }
        }
        return badges.findByUserIdOrderByEarnedAtAscIdAsc(userId).stream()
                .map(b -> new BadgeResponse(b.getBadge(), b.getBadge().title(), b.getBadge().description(), b.getEarnedAt()))
                .toList();
    }

    private Set<Badge> earnedNow(long userId, TreeSet<LocalDate> days) {
        Set<Badge> earned = EnumSet.noneOf(Badge.class);
        long movements = stats.movements(userId);
        if (movements >= 1) earned.add(Badge.FIRST_MOVEMENT);
        if (movements >= 100) earned.add(Badge.MOVEMENTS_100);
        int best = SocialStats.bestStreak(days);
        if (best >= 7) earned.add(Badge.STREAK_7);
        if (best >= 30) earned.add(Badge.STREAK_30);
        if (stats.goalsCompleted(userId) >= 1) earned.add(Badge.FIRST_GOAL);
        if (stats.podiums(userId) >= 1) earned.add(Badge.FIRST_PODIUM);
        if (stats.raceWins(userId) >= 1) earned.add(Badge.FIRST_RACE_WIN);
        if (stats.splitsSettled(userId) >= 1) earned.add(Badge.FIRST_SPLIT_SETTLED);
        if (friendships.findAllOf(userId).stream().anyMatch(f -> f.getStatus() == Friendship.Status.ACCEPTED)) {
            earned.add(Badge.FIRST_FRIEND);
        }
        return earned;
    }
}
