package com.checkout.backend.social;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.portfoliogame.service.PortfolioGameService;
import com.checkout.backend.race.service.RaceService;
import com.checkout.backend.security.RateLimiter;
import com.checkout.backend.updown.service.UpDownService;
import com.checkout.backend.user.model.User;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Invitar amigos a una sala que ya existe: les llega un aviso con el enlace de la
 * sala (en la web abre la sala; en la app, la pantalla del juego).
 */
@Service
public class RoomInviteService {

    public enum Game { RACE, UPDOWN, PORTFOLIO }

    private static final int MAX_FRIENDS = 20;

    private final FriendService friends;
    private final RaceService races;
    private final UpDownService updown;
    private final PortfolioGameService portfolio;
    private final RateLimiter rateLimiter;

    public RoomInviteService(FriendService friends, RaceService races, UpDownService updown, PortfolioGameService portfolio,
                             RateLimiter rateLimiter) {
        this.friends = friends;
        this.races = races;
        this.updown = updown;
        this.portfolio = portfolio;
        this.rateLimiter = rateLimiter;
    }

    public record InviteResult(int invited) {
    }

    public InviteResult invite(User user, Game game, String rawCode, List<Long> friendIds) {
        if (game == null) {
            throw new InvalidRequestException("Falta el juego de la sala.");
        }
        String code = rawCode == null ? "" : rawCode.strip().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9]{6}")) {
            throw new InvalidRequestException("El código de la sala tiene 6 letras y números.");
        }
        Set<Long> ids = new LinkedHashSet<>(friendIds == null ? List.of() : friendIds);
        if (ids.isEmpty() || ids.size() > MAX_FRIENDS) {
            throw new InvalidRequestException("Elige entre 1 y " + MAX_FRIENDS + " amigos.");
        }
        rateLimiter.check("room-invite:" + user.getId(), 60, Duration.ofHours(1), "Mandaste muchas invitaciones seguidas. Espera un rato.");
        // Que la sala exista (cada juego responde 404 si no).
        String path = switch (game) {
            case RACE -> {
                races.view(user, code);
                yield "/carrera/" + code;
            }
            case UPDOWN -> {
                updown.view(user, code);
                yield "/minijuegos/sube-o-baja/" + code;
            }
            case PORTFOLIO -> {
                portfolio.view(user, code);
                yield "/minijuegos/arma-tu-portafolio/" + code;
            }
        };
        String name = switch (game) {
            case RACE -> "la Carrera de trading";
            case UPDOWN -> "¿Sube o baja?";
            case PORTFOLIO -> "Arma tu portafolio";
        };
        for (Long id : ids) {
            friends.requireFriend(user, id);
        }
        for (Long id : ids) {
            friends.notifyFriend(id, user.getName() + " te invita a jugar", "Sala de " + name + " con el código " + code + ". ¡Entra ya!",
                    path, "room-invite:" + code + ":" + id);
        }
        return new InviteResult(ids.size());
    }
}
