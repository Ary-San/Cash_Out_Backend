package com.checkout.backend.social;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Las cifras de la tarjeta social, leidas de las tablas que ya existen. Solo lo que
 * los amigos pueden ver: fichas GANADAS, racha, juegos e insignias. Nada de saldo,
 * movimientos ni metas (de los movimientos solo se cuentan los dias, no los montos).
 */
@Component
public class SocialStats {

    /** De donde salen las fichas ganadas. Lo que no esta aqui (bienvenida, ventas, reembolsos) no cuenta. */
    public enum Source { MOVEMENTS, GOALS, GAMES, PODIUMS, RACES }

    private static final Map<String, Source> REASONS = Map.of(
            "MOVEMENT", Source.MOVEMENTS, "DAILY_BONUS", Source.MOVEMENTS, "GOAL_COMPLETED", Source.GOALS,
            "MINIGAME", Source.GAMES, "ROOM_PRIZE", Source.PODIUMS, "RACE_PRIZE", Source.RACES);
    /** Las fichas ganadas jugando: lo que cuenta en el ranking semanal. */
    static final List<String> PLAYING = List.of("MINIGAME", "ROOM_PRIZE", "RACE_PRIZE");

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public SocialStats(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
        this.jdbc = jdbc;
        this.named = named;
    }

    /** Fichas ganadas por origen, desde una fecha (o desde siempre si es null). */
    public Map<Source, BigDecimal> earned(long userId, LocalDateTime since) {
        return earned(userId, since, null);
    }

    /** Fichas ganadas por origen en un tramo [since, until). */
    public Map<Source, BigDecimal> earned(long userId, LocalDateTime since, LocalDateTime until) {
        Map<Source, BigDecimal> bySource = new EnumMap<>(Source.class);
        for (Source source : Source.values()) {
            bySource.put(source, BigDecimal.ZERO);
        }
        MapSqlParameterSource params = new MapSqlParameterSource("userId", userId).addValue("reasons", REASONS.keySet())
                .addValue("since", since == null ? LocalDateTime.of(2000, 1, 1, 0, 0) : since)
                .addValue("until", until == null ? LocalDateTime.of(9999, 1, 1, 0, 0) : until);
        named.query("""
                SELECT t.reason, SUM(t.amount) AS total FROM token_transactions t
                JOIN token_wallets w ON w.id = t.token_wallet_id
                WHERE w.user_id = :userId AND t.amount > 0 AND t.reason IN (:reasons) AND t.created_at >= :since AND t.created_at < :until
                GROUP BY t.reason
                """, params, rs -> {
            Source source = REASONS.get(rs.getString("reason"));
            bySource.merge(source, rs.getBigDecimal("total"), BigDecimal::add);
        });
        return bySource;
    }

    /** Fichas ganadas jugando desde una fecha, para varios usuarios a la vez (el ranking). */
    public Map<Long, BigDecimal> earnedPlaying(Collection<Long> userIds, LocalDateTime since) {
        Map<Long, BigDecimal> result = new HashMap<>();
        if (userIds.isEmpty()) {
            return result;
        }
        MapSqlParameterSource params = new MapSqlParameterSource("ids", userIds).addValue("reasons", PLAYING).addValue("since", since);
        named.query("""
                SELECT w.user_id, SUM(t.amount) AS total FROM token_transactions t
                JOIN token_wallets w ON w.id = t.token_wallet_id
                WHERE w.user_id IN (:ids) AND t.amount > 0 AND t.reason IN (:reasons) AND t.created_at >= :since
                GROUP BY w.user_id
                """, params, rs -> {
            result.put(rs.getLong("user_id"), rs.getBigDecimal("total"));
        });
        return result;
    }

    /** Los dias en que anoto algo (un gasto o un ingreso), sin montos. */
    public TreeSet<LocalDate> recordingDays(long userId) {
        TreeSet<LocalDate> days = new TreeSet<>();
        jdbc.query("SELECT DISTINCT CAST(created_at AS DATE) AS d FROM expenses WHERE user_id = ? "
                        + "UNION SELECT DISTINCT CAST(created_at AS DATE) AS d FROM incomes WHERE user_id = ?",
                rs -> {
                    days.add(rs.getDate("d").toLocalDate());
                }, userId, userId);
        return days;
    }

    /** La racha que sigue viva: dias seguidos hasta hoy, o hasta ayer si hoy todavia no anoto. */
    public static int currentStreak(TreeSet<LocalDate> days, LocalDate today) {
        LocalDate day = days.contains(today) ? today : today.minusDays(1);
        int streak = 0;
        while (days.contains(day)) {
            streak++;
            day = day.minusDays(1);
        }
        return streak;
    }

    public static int bestStreak(TreeSet<LocalDate> days) {
        int best = 0;
        int run = 0;
        LocalDate previous = null;
        for (LocalDate day : days) {
            run = previous != null && previous.plusDays(1).equals(day) ? run + 1 : 1;
            best = Math.max(best, run);
            previous = day;
        }
        return best;
    }

    public long movements(long userId) {
        return count("SELECT (SELECT COUNT(*) FROM expenses WHERE user_id = ?) + (SELECT COUNT(*) FROM incomes WHERE user_id = ?)", userId, userId);
    }

    public long goalsCompleted(long userId) {
        return count("SELECT COUNT(*) FROM savings_goals WHERE user_id = ? AND status = 'COMPLETED'", userId);
    }

    public long podiums(long userId) {
        return count("SELECT COUNT(*) FROM token_transactions t JOIN token_wallets w ON w.id = t.token_wallet_id "
                + "WHERE w.user_id = ? AND t.reason = 'ROOM_PRIZE' AND t.amount > 0", userId);
    }

    public long raceWins(long userId) {
        return count("SELECT COUNT(*) FROM race_players WHERE user_id = ? AND final_rank = 1", userId);
    }

    /** Cuentas compartidas saldadas: pague yo y todos me devolvieron, o pago otro y ya le devolvi. */
    public long splitsSettled(long userId) {
        return count("""
                SELECT COUNT(*) FROM split_bills b WHERE b.user_id = ? AND (
                  (b.paid_by_me = TRUE AND NOT EXISTS (SELECT 1 FROM split_parts p WHERE p.bill_id = b.id AND p.status = 'PENDING'))
                  OR (b.paid_by_me = FALSE AND b.settled_at IS NOT NULL))
                """, userId);
    }

    /** El mejor puntaje y las partidas por minijuego, los mas jugados primero. */
    public List<GameStat> games(long userId) {
        return jdbc.query("""
                SELECT m.title, MAX(s.score) AS best, COUNT(*) AS plays FROM minigame_sessions s
                JOIN minigames m ON m.id = s.minigame_id WHERE s.user_id = ?
                GROUP BY m.title ORDER BY COUNT(*) DESC, m.title
                """, (rs, i) -> new GameStat(rs.getString("title"), rs.getInt("best"), rs.getInt("plays")), userId)
                .stream().limit(6).toList();
    }

    public record GameStat(String title, int bestScore, int plays) {
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }
}
