package com.checkout.backend.social;

import com.checkout.backend.exceptions.DuplicateResourceException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.social.UpDownChallenge.Status;
import com.checkout.backend.updown.model.UpDownCase;
import com.checkout.backend.updown.model.UpDownChoice;
import com.checkout.backend.updown.repository.UpDownCaseRepository;
import com.checkout.backend.user.model.User;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Desafios de ¿Sube o baja? entre amigos: el que reta elige al amigo, salen 5 casos
 * al azar y los dos responden los MISMOS, cada uno cuando pueda (hasta 7 dias). Al
 * responder el segundo, gana el de mas aciertos y se avisa a los dos. No hay fichas
 * en juego: es por el gusto de ganar (y para que nadie lo use para farmear).
 */
@Service
public class ChallengeService {

    static final int CASES = 5;
    static final int MAX_PENDING_SENT = 5;
    private static final int DAYS_TO_PLAY = 7;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UpDownChallengeRepository challenges;
    private final UpDownCaseRepository cases;
    private final FriendService friends;
    private final Clock clock;

    public ChallengeService(UpDownChallengeRepository challenges, UpDownCaseRepository cases, FriendService friends, Clock clock) {
        this.challenges = challenges;
        this.cases = cases;
        this.friends = friends;
        this.clock = clock;
    }

    /** Un caso para jugar: sin el resultado hasta que uno ya respondio. */
    public record CaseView(Long id, String name, String sector, LocalDate date, String context,
                           UpDownChoice outcome, Double changePercent, String lesson) {
    }

    /**
     * @param myTurn  me toca responder
     * @param result  WON, LOST o TIE cuando los dos jugaron; null antes
     */
    public record ChallengeView(Long id, String opponentName, boolean sentByMe, Status status, boolean myTurn,
                                Integer myScore, Integer theirScore, String result, LocalDateTime expiresAt,
                                List<CaseView> cases, List<UpDownChoice> myAnswers, List<UpDownChoice> theirAnswers) {
    }

    @Transactional
    public List<ChallengeView> list(User user) {
        return challenges.findAllOf(user.getId()).stream().map(c -> view(c, user.getId(), false)).toList();
    }

    @Transactional
    public ChallengeView get(User user, Long id) {
        return view(owned(user, id), user.getId(), true);
    }

    @Transactional
    public ChallengeView create(User user, Long friendId) {
        friends.requireFriend(user, friendId);
        if (challenges.countByChallengerIdAndStatus(user.getId(), Status.PENDING) >= MAX_PENDING_SENT) {
            throw new DuplicateResourceException("Ya tienes " + MAX_PENDING_SENT + " desafíos esperando respuesta. Espera a que los jueguen.");
        }
        List<UpDownCase> pool = new ArrayList<>(cases.findByActiveTrue().stream().filter(c -> c.getChangePercent() != null).toList());
        if (pool.size() < CASES) {
            throw new InvalidRequestException("Todavía no hay suficientes casos de ¿Sube o baja? para un desafío.");
        }
        Collections.shuffle(pool, RANDOM);
        // Sin repetir dia: dos noticias del mismo dia se contradirian.
        List<UpDownCase> picked = new ArrayList<>();
        Set<LocalDate> days = new HashSet<>();
        for (UpDownCase c : pool) {
            if (picked.size() < CASES && days.add(c.getCutoff())) picked.add(c);
        }
        if (picked.size() < CASES) {
            throw new InvalidRequestException("Todavía no hay suficientes casos de ¿Sube o baja? para un desafío.");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        UpDownChallenge c = new UpDownChallenge();
        c.setChallengerId(user.getId());
        c.setOpponentId(friendId);
        c.setCaseIds(picked.stream().map(x -> x.getId().toString()).collect(Collectors.joining(",")));
        c.setStatus(Status.PENDING);
        c.setCreatedAt(now);
        c.setExpiresAt(now.plusDays(DAYS_TO_PLAY));
        challenges.save(c);
        friends.notifyFriend(friendId, "Te desafiaron a ¿Sube o baja?",
                user.getName() + " te reta con 5 casos. Tienes " + DAYS_TO_PLAY + " días para jugarlos.", "/amigos/desafios/" + c.getId(),
                "challenge:" + c.getId());
        return view(c, user.getId(), true);
    }

    /** Responde los 5 casos de una vez. Cuando responde el segundo, se cierra y se avisa el resultado. */
    @Transactional
    public ChallengeView answer(User user, Long id, List<UpDownChoice> answers) {
        UpDownChallenge c = owned(user, id);
        expireIfLate(c);
        if (c.getStatus() != Status.PENDING) {
            throw new InvalidRequestException("Este desafío ya terminó.");
        }
        if (answers == null || answers.size() != CASES || answers.contains(null)) {
            throw new InvalidRequestException("Responde los " + CASES + " casos: sube, igual o baja.");
        }
        boolean challenger = c.getChallengerId().equals(user.getId());
        if ((challenger ? c.getChallengerAnswers() : c.getOpponentAnswers()) != null) {
            throw new DuplicateResourceException("Ya jugaste este desafío.");
        }
        List<UpDownCase> played = casesOf(c);
        int score = 0;
        for (int i = 0; i < CASES; i++) {
            if (answers.get(i) == UpDownChoice.of(played.get(i).getChangePercent().doubleValue())) score++;
        }
        String text = answers.stream().map(Enum::name).collect(Collectors.joining(","));
        if (challenger) {
            c.setChallengerAnswers(text);
            c.setChallengerScore(score);
        } else {
            c.setOpponentAnswers(text);
            c.setOpponentScore(score);
        }
        if (c.getChallengerAnswers() != null && c.getOpponentAnswers() != null) {
            c.setStatus(Status.DONE);
            c.setFinishedAt(LocalDateTime.now(clock));
            tellResult(c, c.getChallengerId(), c.getChallengerScore(), c.getOpponentScore(), c.getOpponentId());
            tellResult(c, c.getOpponentId(), c.getOpponentScore(), c.getChallengerScore(), c.getChallengerId());
        }
        return view(c, user.getId(), true);
    }

    /** Solo el retado puede rechazarlo, y solo si todavia no jugo. */
    @Transactional
    public ChallengeView decline(User user, Long id) {
        UpDownChallenge c = owned(user, id);
        if (!c.getOpponentId().equals(user.getId()) || c.getStatus() != Status.PENDING || c.getOpponentAnswers() != null) {
            throw new InvalidRequestException("Este desafío ya no se puede rechazar.");
        }
        c.setStatus(Status.DECLINED);
        c.setFinishedAt(LocalDateTime.now(clock));
        return view(c, user.getId(), true);
    }

    // ----------------------------------------------------------------

    private void tellResult(UpDownChallenge c, Long who, int mine, int theirs, Long other) {
        String verdict = mine > theirs ? "¡Ganaste!" : mine < theirs ? "Perdiste esta vez." : "Empataron.";
        friends.notifyFriend(who, "Resultado del desafío con " + friends.nameOf(other),
                verdict + " Acertaste " + mine + " de " + CASES + "; " + friends.nameOf(other) + ", " + theirs + ".",
                "/amigos/desafios/" + c.getId(), "challenge-result:" + c.getId());
    }

    private void expireIfLate(UpDownChallenge c) {
        if (c.getStatus() == Status.PENDING && LocalDateTime.now(clock).isAfter(c.getExpiresAt())) {
            c.setStatus(Status.EXPIRED);
            c.setFinishedAt(c.getExpiresAt());
        }
    }

    private UpDownChallenge owned(User user, Long id) {
        return challenges.findById(id)
                .filter(c -> c.getChallengerId().equals(user.getId()) || c.getOpponentId().equals(user.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("Desafío", id));
    }

    private List<UpDownCase> casesOf(UpDownChallenge c) {
        List<Long> ids = Arrays.stream(c.getCaseIds().split(",")).map(Long::valueOf).toList();
        Map<Long, UpDownCase> byId = cases.findAllById(ids).stream().collect(Collectors.toMap(UpDownCase::getId, Function.identity()));
        return ids.stream().map(byId::get).toList();
    }

    private static List<UpDownChoice> answers(String text) {
        return text == null ? null : Arrays.stream(text.split(",")).map(UpDownChoice::valueOf).toList();
    }

    private ChallengeView view(UpDownChallenge c, Long me, boolean withCases) {
        expireIfLate(c);
        boolean challenger = c.getChallengerId().equals(me);
        List<UpDownChoice> mine = answers(challenger ? c.getChallengerAnswers() : c.getOpponentAnswers());
        List<UpDownChoice> theirs = answers(challenger ? c.getOpponentAnswers() : c.getChallengerAnswers());
        Integer myScore = challenger ? c.getChallengerScore() : c.getOpponentScore();
        Integer theirScore = challenger ? c.getOpponentScore() : c.getChallengerScore();
        boolean done = c.getStatus() == Status.DONE;
        String result = !done ? null : myScore > theirScore ? "WON" : myScore < theirScore ? "LOST" : "TIE";
        List<CaseView> caseViews = List.of();
        if (withCases) {
            // El resultado de cada caso se ve solo despues de responder (si no, se podria copiar).
            boolean reveal = mine != null || c.getStatus() != Status.PENDING;
            caseViews = casesOf(c).stream().map(x -> new CaseView(x.getId(), x.getName(), x.getSector(), x.getCutoff(), x.getContext(),
                    reveal ? UpDownChoice.of(x.getChangePercent().doubleValue()) : null,
                    reveal ? x.getChangePercent().doubleValue() : null, reveal ? x.getLesson() : null)).toList();
        }
        return new ChallengeView(c.getId(), friends.nameOf(challenger ? c.getOpponentId() : c.getChallengerId()), challenger,
                c.getStatus(), c.getStatus() == Status.PENDING && mine == null, myScore, done ? theirScore : null, result,
                c.getExpiresAt(), caseViews, mine, done ? theirs : null);
    }
}
