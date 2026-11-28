package com.checkout.backend.social;

import com.checkout.backend.exceptions.DuplicateResourceException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.notification.center.Notification;
import com.checkout.backend.notification.center.NotificationService;
import com.checkout.backend.security.RateLimiter;
import com.checkout.backend.social.Friendship.Status;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.model.UserStatus;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Amigos dentro de la app: un codigo personal para agregarse, solicitudes,
 * eliminar o bloquear, la tarjeta social y el ranking semanal.
 *
 * Privacidad: un amigo solo ve fichas GANADAS, racha, insignias y juegos, y solo
 * si el otro no escondio su tarjeta. Nunca saldo, movimientos ni metas.
 */
@Service
public class FriendService {

    private static final Logger log = LoggerFactory.getLogger(FriendService.class);
    /** Sin 0/O ni 1/I/L: se dicta o se copia sin confundirse. */
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 8;
    /** Solicitudes por cuenta y hora: nadie puede probar codigos en serie. */
    static final int REQUESTS_PER_HOUR = 20;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final FriendshipRepository friendships;
    private final UserRepository users;
    private final SocialStats stats;
    private final BadgeService badges;
    private final NotificationService notifications;
    private final RateLimiter rateLimiter;
    private final Clock clock;

    public FriendService(FriendshipRepository friendships, UserRepository users, SocialStats stats, BadgeService badges,
                         NotificationService notifications, RateLimiter rateLimiter, Clock clock) {
        this.friendships = friendships;
        this.users = users;
        this.stats = stats;
        this.badges = badges;
        this.notifications = notifications;
        this.rateLimiter = rateLimiter;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- contratos

    public record Person(Long userId, String name, LocalDateTime since) {
    }

    public record Request(Long id, Long userId, String name, LocalDateTime createdAt) {
    }

    /** Mis amigos, las solicitudes que me llegaron y las que mande. */
    public record FriendsResponse(List<Person> friends, List<Request> incoming, List<Request> outgoing) {
    }

    public record MeResponse(String code, boolean visible, Card card) {
    }

    /**
     * La tarjeta social. Con hidden=true el amigo la escondio: solo va el nombre.
     *
     * @param sources fichas ganadas desde siempre, por origen
     */
    public record Card(Long userId, String name, boolean hidden, BigDecimal monthEarned, BigDecimal totalEarned,
                       Map<SocialStats.Source, BigDecimal> sources, int streak, int bestStreak,
                       List<BadgeService.BadgeResponse> badges, List<SocialStats.GameStat> games, long raceWins, long podiums) {
    }

    public record RankingRow(int position, Long userId, String name, BigDecimal tokens, boolean me) {
    }

    public record Ranking(LocalDate weekStart, List<RankingRow> rows) {
    }

    // ---------------------------------------------------------------- yo

    @Transactional
    public MeResponse me(User user) {
        User fresh = users.findById(user.getId()).orElseThrow();
        return new MeResponse(code(fresh), fresh.isSocialVisible(), card(fresh, false));
    }

    @Transactional
    public MeResponse setVisible(User user, boolean visible) {
        User fresh = users.findById(user.getId()).orElseThrow();
        fresh.setSocialVisible(visible);
        return new MeResponse(code(fresh), visible, card(fresh, false));
    }

    /** El codigo personal: se crea la primera vez que se pide. */
    private String code(User user) {
        if (user.getFriendCode() == null) {
            String code;
            do {
                StringBuilder sb = new StringBuilder(CODE_LENGTH);
                for (int i = 0; i < CODE_LENGTH; i++) {
                    sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
                }
                code = sb.toString();
            } while (users.existsByFriendCode(code));
            user.setFriendCode(code);
        }
        return user.getFriendCode();
    }

    // ---------------------------------------------------------------- amigos

    @Transactional(readOnly = true)
    public FriendsResponse list(User user) {
        List<Person> friends = new ArrayList<>();
        List<Request> incoming = new ArrayList<>();
        List<Request> outgoing = new ArrayList<>();
        for (Friendship f : friendships.findAllOf(user.getId())) {
            Long otherId = f.other(user.getId());
            String name = users.findById(otherId).map(User::getName).orElse("Alguien");
            switch (f.getStatus()) {
                case ACCEPTED -> friends.add(new Person(otherId, name, f.getUpdatedAt()));
                case PENDING -> {
                    Request request = new Request(f.getId(), otherId, name, f.getCreatedAt());
                    if (f.getActorId().equals(user.getId())) outgoing.add(request);
                    else incoming.add(request);
                }
                case BLOCKED -> {
                    // No se muestra: ni al que bloqueo ni al bloqueado.
                }
            }
        }
        friends.sort(Comparator.comparing(Person::name, String.CASE_INSENSITIVE_ORDER));
        return new FriendsResponse(friends, incoming, outgoing);
    }

    /**
     * Manda una solicitud por codigo. Si el otro ya me la habia mandado, quedan como
     * amigos. Un codigo que no existe, el propio bloqueo o haber sido bloqueado dan
     * la misma respuesta: no se revela quien bloqueo a quien.
     */
    @Transactional
    public FriendsResponse request(User user, String rawCode) {
        rateLimiter.check("friend-request:" + user.getId(), REQUESTS_PER_HOUR, Duration.ofHours(1),
                "Mandaste muchas solicitudes seguidas. Espera un rato.");
        String code = rawCode == null ? "" : rawCode.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (!code.matches("[" + ALPHABET + "]{" + CODE_LENGTH + "}")) {
            throw new InvalidRequestException("El código tiene 8 letras y números, por ejemplo K7M2Q9XA.");
        }
        User other = users.findByFriendCode(code).filter(u -> u.getStatus() == UserStatus.ACTIVE)
                .orElseThrow(() -> new ResourceNotFoundException("No encontramos a nadie con ese código."));
        if (other.getId().equals(user.getId())) {
            throw new InvalidRequestException("Ese es tu propio código.");
        }
        long low = Math.min(user.getId(), other.getId());
        long high = Math.max(user.getId(), other.getId());
        LocalDateTime now = LocalDateTime.now(clock);
        Friendship existing = friendships.findByUserLowAndUserHigh(low, high).orElse(null);
        if (existing != null) {
            switch (existing.getStatus()) {
                case ACCEPTED -> throw new DuplicateResourceException("Ya son amigos.");
                case BLOCKED -> throw new ResourceNotFoundException("No encontramos a nadie con ese código.");
                case PENDING -> {
                    if (existing.getActorId().equals(user.getId())) {
                        throw new DuplicateResourceException("Ya le mandaste una solicitud: falta que la acepte.");
                    }
                    accept(existing, user, now);
                    return list(user);
                }
            }
        }
        Friendship f = new Friendship();
        f.setUserLow(low);
        f.setUserHigh(high);
        f.setActorId(user.getId());
        f.setStatus(Status.PENDING);
        f.setCreatedAt(now);
        f.setUpdatedAt(now);
        friendships.save(f);
        tell(other.getId(), "Solicitud de amistad", user.getName() + " quiere agregarte como amigo en Cash-Out.", "friend-request:" + f.getId());
        return list(user);
    }

    @Transactional
    public FriendsResponse accept(User user, Long requestId) {
        Friendship f = incoming(user, requestId);
        accept(f, user, LocalDateTime.now(clock));
        return list(user);
    }

    /** Rechazar borra la solicitud: el otro puede volver a mandarla mas adelante. */
    @Transactional
    public FriendsResponse reject(User user, Long requestId) {
        friendships.delete(incoming(user, requestId));
        return list(user);
    }

    /** Eliminar a un amigo o cancelar una solicitud que mande. */
    @Transactional
    public FriendsResponse remove(User user, Long otherId) {
        Friendship f = pair(user.getId(), otherId);
        if (f == null || f.getStatus() == Status.BLOCKED) {
            throw new ResourceNotFoundException("Amigo", otherId);
        }
        friendships.delete(f);
        return list(user);
    }

    /** Bloquear: deja de ser amigo y ya no puede mandarle solicitudes. */
    @Transactional
    public FriendsResponse block(User user, Long otherId) {
        Friendship f = pair(user.getId(), otherId);
        if (f == null || (f.getStatus() == Status.BLOCKED && !f.getActorId().equals(user.getId()))) {
            throw new ResourceNotFoundException("Amigo", otherId);
        }
        f.setStatus(Status.BLOCKED);
        f.setActorId(user.getId());
        f.setUpdatedAt(LocalDateTime.now(clock));
        return list(user);
    }

    // ---------------------------------------------------------------- tarjeta y ranking

    /** La tarjeta de un amigo. Si no son amigos, 404; si la escondio, solo el nombre. */
    @Transactional
    public Card friendCard(User user, Long otherId) {
        Friendship f = pair(user.getId(), otherId);
        if (f == null || f.getStatus() != Status.ACCEPTED) {
            throw new ResourceNotFoundException("Amigo", otherId);
        }
        User other = users.findById(otherId).orElseThrow(() -> new ResourceNotFoundException("Amigo", otherId));
        return card(other, !other.isSocialVisible());
    }

    /** Fichas ganadas jugando esta semana (desde el lunes), mis amigos y yo. Quien escondio su tarjeta no aparece. */
    @Transactional(readOnly = true)
    public Ranking ranking(User user) {
        LocalDate monday = LocalDate.now(clock).with(DayOfWeek.MONDAY);
        List<Long> ids = new ArrayList<>();
        ids.add(user.getId());
        for (Friendship f : friendships.findAllOf(user.getId())) {
            if (f.getStatus() == Status.ACCEPTED) ids.add(f.other(user.getId()));
        }
        Map<Long, BigDecimal> tokens = stats.earnedPlaying(ids, monday.atStartOfDay());
        List<User> people = users.findAllById(ids).stream()
                .filter(u -> u.getId().equals(user.getId()) || u.isSocialVisible()).toList();
        List<User> sorted = new ArrayList<>(people);
        sorted.sort(Comparator.comparing((User u) -> tokens.getOrDefault(u.getId(), BigDecimal.ZERO)).reversed()
                .thenComparing(User::getName, String.CASE_INSENSITIVE_ORDER));
        List<RankingRow> rows = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            User u = sorted.get(i);
            rows.add(new RankingRow(i + 1, u.getId(), u.getName(), tokens.getOrDefault(u.getId(), BigDecimal.ZERO),
                    u.getId().equals(user.getId())));
        }
        return new Ranking(monday, rows);
    }

    private Card card(User owner, boolean hidden) {
        if (hidden) {
            return new Card(owner.getId(), owner.getName(), true, null, null, null, 0, 0, List.of(), List.of(), 0, 0);
        }
        TreeSet<LocalDate> days = stats.recordingDays(owner.getId());
        LocalDate today = LocalDate.now(clock);
        Map<SocialStats.Source, BigDecimal> total = stats.earned(owner.getId(), null);
        Map<SocialStats.Source, BigDecimal> month = stats.earned(owner.getId(), today.withDayOfMonth(1).atStartOfDay());
        return new Card(owner.getId(), owner.getName(), false, sum(month), sum(total), total,
                SocialStats.currentStreak(days, today), SocialStats.bestStreak(days), badges.refresh(owner.getId(), days),
                stats.games(owner.getId()), stats.raceWins(owner.getId()), stats.podiums(owner.getId()));
    }

    // ---------------------------------------------------------------- para las otras partes de la ola

    /** Si a y b son amigos (solicitud aceptada). */
    @Transactional(readOnly = true)
    public boolean areFriends(Long a, Long b) {
        Friendship f = pair(a, b);
        return f != null && f.getStatus() == Status.ACCEPTED;
    }

    /** Corta si no son amigos: lo usan los desafios, los retos y las cuentas compartidas. */
    public void requireFriend(User user, Long otherId) {
        if (!areFriends(user.getId(), otherId)) {
            throw new ResourceNotFoundException("Amigo", otherId);
        }
    }

    public String nameOf(Long userId) {
        return users.findById(userId).map(User::getName).orElse("Alguien");
    }

    /** Avisa en la campanita de otra persona (las otras partes de la ola lo usan para sus avisos). */
    public void notifyFriend(Long userId, String title, String body, String link, String dedupeKey) {
        try {
            notifications.notify(userId, Notification.Type.SOCIAL, title, body, link, dedupeKey);
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar a {}: {}", userId, e.getMessage());
        }
    }

    // ---------------------------------------------------------------- ayudas

    private void accept(Friendship f, User accepter, LocalDateTime now) {
        Long requester = f.getActorId();
        f.setStatus(Status.ACCEPTED);
        f.setActorId(accepter.getId());
        f.setUpdatedAt(now);
        tell(requester, "Ahora son amigos", accepter.getName() + " aceptó tu solicitud de amistad.", "friend-accepted:" + f.getId());
    }

    private Friendship incoming(User user, Long requestId) {
        return friendships.findById(requestId)
                .filter(f -> f.getStatus() == Status.PENDING && !f.getActorId().equals(user.getId())
                        && (f.getUserLow().equals(user.getId()) || f.getUserHigh().equals(user.getId())))
                .orElseThrow(() -> new ResourceNotFoundException("Solicitud", requestId));
    }

    private Friendship pair(Long a, Long b) {
        if (b == null || a.equals(b)) {
            return null;
        }
        return friendships.findByUserLowAndUserHigh(Math.min(a, b), Math.max(a, b)).orElse(null);
    }

    private static BigDecimal sum(Map<SocialStats.Source, BigDecimal> bySource) {
        return bySource.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void tell(Long userId, String title, String body, String dedupeKey) {
        try {
            notifications.notify(userId, Notification.Type.SOCIAL, title, body, "/amigos", dedupeKey);
        } catch (RuntimeException e) {
            log.warn("No se pudo avisar a {}: {}", userId, e.getMessage());
        }
    }
}
