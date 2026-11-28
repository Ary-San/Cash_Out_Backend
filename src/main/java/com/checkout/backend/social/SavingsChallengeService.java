package com.checkout.backend.social;

import com.checkout.backend.exceptions.DuplicateResourceException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.social.SavingsChallenge.Member;
import com.checkout.backend.token_wallet.service.TokenWalletService;
import com.checkout.backend.token_wallet.tktransaction.model.TokenReason;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Retos de ahorro entre amigos: una meta comun ("S/ 200 en diciembre") que cada uno
 * cumple con lo suyo. Lo ahorrado es lo que entro menos lo que salio en esas fechas.
 *
 * Privacidad: cada uno ve su monto; de los demas, solo el porcentaje. Al llegar a la
 * meta dentro del plazo gana fichas una sola vez y se avisa a los demas.
 */
@Service
public class SavingsChallengeService {

    static final BigDecimal REWARD = new BigDecimal("30");
    private static final BigDecimal MIN_TARGET = new BigDecimal("10");
    private static final BigDecimal MAX_TARGET = new BigDecimal("100000");
    private static final int MIN_DAYS = 7;
    private static final int MAX_DAYS = 92;
    private static final int MAX_ACTIVE_CREATED = 3;

    private final SavingsChallengeRepository challenges;
    private final FriendService friends;
    private final UserRepository users;
    private final TokenWalletService wallet;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public SavingsChallengeService(SavingsChallengeRepository challenges, FriendService friends, UserRepository users,
                                   TokenWalletService wallet, JdbcTemplate jdbc, Clock clock) {
        this.challenges = challenges;
        this.friends = friends;
        this.users = users;
        this.wallet = wallet;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public record CreateRequest(String title, BigDecimal target, LocalDate startsOn, LocalDate endsOn, List<Long> friendIds) {
    }

    /**
     * @param saved solo para mi (de los demas va null): lo que llevo ahorrado
     * @param percent de 0 a 100 (puede pasarse)
     */
    public record MemberView(Long userId, String name, boolean me, Member.Status status, BigDecimal saved, int percent,
                             boolean completed) {
    }

    /** @param myStatus INVITED si me falta aceptar */
    public record ChallengeView(Long id, String title, BigDecimal target, LocalDate startsOn, LocalDate endsOn, boolean finished,
                                long daysLeft, Member.Status myStatus, List<MemberView> members) {
    }

    @Transactional
    public List<ChallengeView> list(User user) {
        return challenges.findAllOf(user.getId()).stream().map(c -> view(c, user)).toList();
    }

    @Transactional
    public ChallengeView create(User user, CreateRequest request) {
        if (request == null) throw new InvalidRequestException("Faltan los datos del reto.");
        String title = request.title() == null ? "" : request.title().replaceAll("\\s+", " ").strip();
        if (title.isEmpty() || title.length() > 80) {
            throw new InvalidRequestException("Ponle un nombre al reto, por ejemplo «Ahorrar S/ 200 en diciembre».");
        }
        BigDecimal target = request.target();
        if (target == null || target.compareTo(MIN_TARGET) < 0 || target.compareTo(MAX_TARGET) > 0 || target.scale() > 2) {
            throw new InvalidRequestException("La meta va de S/ 10 a S/ 100,000, con hasta 2 decimales.");
        }
        LocalDate today = LocalDate.now(clock);
        LocalDate start = request.startsOn() == null ? today : request.startsOn();
        LocalDate end = request.endsOn();
        if (end == null || start.isBefore(today.minusDays(31))) {
            throw new InvalidRequestException("Elige hasta cuándo dura el reto.");
        }
        long length = ChronoUnit.DAYS.between(start, end);
        if (length < MIN_DAYS || length > MAX_DAYS || end.isBefore(today)) {
            throw new InvalidRequestException("El reto dura entre " + MIN_DAYS + " y " + MAX_DAYS + " días y tiene que terminar en el futuro.");
        }
        Set<Long> invited = new LinkedHashSet<>(request.friendIds() == null ? List.of() : request.friendIds());
        invited.remove(user.getId());
        if (invited.isEmpty() || invited.size() > 10) {
            throw new InvalidRequestException("Invita entre 1 y 10 amigos.");
        }
        for (Long friendId : invited) {
            friends.requireFriend(user, friendId);
        }
        if (challenges.countByCreatorIdAndEndsOnGreaterThanEqual(user.getId(), today) >= MAX_ACTIVE_CREATED) {
            throw new DuplicateResourceException("Ya tienes " + MAX_ACTIVE_CREATED + " retos en curso. Espera a que termine alguno.");
        }
        SavingsChallenge c = new SavingsChallenge();
        c.setCreatorId(user.getId());
        c.setTitle(title);
        c.setTarget(target.setScale(2, RoundingMode.UNNECESSARY));
        c.setStartsOn(start);
        c.setEndsOn(end);
        c.setCreatedAt(LocalDateTime.now(clock));
        c.getMembers().add(member(user.getId(), Member.Status.ACCEPTED));
        invited.forEach(id -> c.getMembers().add(member(id, Member.Status.INVITED)));
        challenges.save(c);
        for (Long friendId : invited) {
            friends.notifyFriend(friendId, "Te invitaron a un reto de ahorro",
                    user.getName() + " te reta: «" + title + "», hasta el " + end + ".", "/amigos/retos", "saving-invite:" + c.getId() + ":" + friendId);
        }
        return view(c, user);
    }

    @Transactional
    public ChallengeView respond(User user, Long id, boolean accept) {
        SavingsChallenge c = owned(user, id);
        Member me = mine(c, user);
        if (me.getStatus() != Member.Status.INVITED) {
            throw new InvalidRequestException("Ya respondiste a este reto.");
        }
        me.setStatus(accept ? Member.Status.ACCEPTED : Member.Status.DECLINED);
        if (accept) {
            friends.notifyFriend(c.getCreatorId(), user.getName() + " se unió a tu reto", "«" + c.getTitle() + "»: ya son más.",
                    "/amigos/retos", "saving-joined:" + c.getId() + ":" + user.getId());
        }
        return view(c, user);
    }

    // ----------------------------------------------------------------

    private ChallengeView view(SavingsChallenge c, User viewer) {
        LocalDate today = LocalDate.now(clock);
        boolean finished = today.isAfter(c.getEndsOn());
        List<MemberView> members = c.getMembers().stream().filter(m -> m.getStatus() != Member.Status.DECLINED).map(m -> {
            BigDecimal saved = m.getStatus() == Member.Status.ACCEPTED ? saved(m.getUserId(), c.getStartsOn(), c.getEndsOn()) : BigDecimal.ZERO;
            if (m.getStatus() == Member.Status.ACCEPTED && m.getCompletedAt() == null && !finished && saved.compareTo(c.getTarget()) >= 0) {
                complete(c, m);
            }
            int percent = saved.signum() <= 0 ? 0 : saved.multiply(BigDecimal.valueOf(100)).divide(c.getTarget(), 0, RoundingMode.DOWN).intValue();
            boolean me = m.getUserId().equals(viewer.getId());
            return new MemberView(m.getUserId(), friends.nameOf(m.getUserId()), me, m.getStatus(), me ? saved : null, percent,
                    m.getCompletedAt() != null);
        }).sorted((a, b) -> Integer.compare(b.percent(), a.percent())).toList();
        return new ChallengeView(c.getId(), c.getTitle(), c.getTarget(), c.getStartsOn(), c.getEndsOn(), finished,
                Math.max(0, ChronoUnit.DAYS.between(today, c.getEndsOn())), mine(c, viewer).getStatus(), members);
    }

    /** Llego a la meta: fichas una vez (el par motivo-referencia es unico) y aviso a los demas. */
    private void complete(SavingsChallenge c, Member m) {
        m.setCompletedAt(LocalDateTime.now(clock));
        User user = users.findById(m.getUserId()).orElseThrow();
        wallet.record(user, REWARD, TokenReason.SAVINGS_CHALLENGE, m.getId());
        friends.notifyFriend(user.getId(), "¡Cumpliste el reto «" + c.getTitle() + "»!", "Ganaste " + REWARD.intValue() + " fichas.",
                "/amigos/retos", "saving-done:" + m.getId());
        for (Member other : c.getMembers()) {
            if (!other.getUserId().equals(user.getId()) && other.getStatus() == Member.Status.ACCEPTED) {
                friends.notifyFriend(other.getUserId(), user.getName() + " cumplió el reto", "«" + c.getTitle() + "». ¿Y tú cómo vas?",
                        "/amigos/retos", "saving-done:" + m.getId() + ":" + other.getUserId());
            }
        }
    }

    /** Lo que entro menos lo que salio en esas fechas (por la fecha de cada movimiento). */
    private BigDecimal saved(long userId, LocalDate from, LocalDate to) {
        BigDecimal in = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM incomes WHERE user_id = ? AND date BETWEEN ? AND ?",
                BigDecimal.class, userId, from, to);
        BigDecimal out = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM expenses WHERE user_id = ? AND date BETWEEN ? AND ?",
                BigDecimal.class, userId, from, to);
        return in.subtract(out);
    }

    private static Member member(Long userId, Member.Status status) {
        Member m = new Member();
        m.setUserId(userId);
        m.setStatus(status);
        return m;
    }

    private SavingsChallenge owned(User user, Long id) {
        return challenges.findById(id).filter(c -> c.getMembers().stream().anyMatch(m -> m.getUserId().equals(user.getId())))
                .orElseThrow(() -> new ResourceNotFoundException("Reto", id));
    }

    private static Member mine(SavingsChallenge c, User user) {
        return c.getMembers().stream().filter(m -> m.getUserId().equals(user.getId())).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Reto", c.getId()));
    }
}
