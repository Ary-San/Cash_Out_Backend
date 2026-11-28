package com.checkout.backend.social;

import com.checkout.backend.updown.model.UpDownChoice;
import com.checkout.backend.user.service.CurrentUserProvider;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Desafios de ¿Sube o baja?, retos de ahorro e invitaciones a salas entre amigos. */
@RestController
public class ChallengeController {

    private final ChallengeService challenges;
    private final SavingsChallengeService savings;
    private final RoomInviteService invites;
    private final CurrentUserProvider currentUser;

    public ChallengeController(ChallengeService challenges, SavingsChallengeService savings, RoomInviteService invites,
                               CurrentUserProvider currentUser) {
        this.challenges = challenges;
        this.savings = savings;
        this.invites = invites;
        this.currentUser = currentUser;
    }

    public record NewChallenge(Long friendId) {
    }

    public record Answers(List<UpDownChoice> answers) {
    }

    public record Response(Boolean accept) {
    }

    public record RoomInvite(RoomInviteService.Game game, String code, List<Long> friendIds) {
    }

    @GetMapping("/challenges")
    public ResponseEntity<List<ChallengeService.ChallengeView>> challenges() {
        return ResponseEntity.ok(challenges.list(currentUser.requireCurrentUser()));
    }

    @PostMapping("/challenges")
    public ResponseEntity<ChallengeService.ChallengeView> challenge(@RequestBody NewChallenge request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(challenges.create(currentUser.requireCurrentUser(), request == null ? null : request.friendId()));
    }

    @GetMapping("/challenges/{id}")
    public ResponseEntity<ChallengeService.ChallengeView> challenge(@PathVariable Long id) {
        return ResponseEntity.ok(challenges.get(currentUser.requireCurrentUser(), id));
    }

    @PostMapping("/challenges/{id}/answers")
    public ResponseEntity<ChallengeService.ChallengeView> answer(@PathVariable Long id, @RequestBody Answers request) {
        return ResponseEntity.ok(challenges.answer(currentUser.requireCurrentUser(), id, request == null ? null : request.answers()));
    }

    @PostMapping("/challenges/{id}/decline")
    public ResponseEntity<ChallengeService.ChallengeView> decline(@PathVariable Long id) {
        return ResponseEntity.ok(challenges.decline(currentUser.requireCurrentUser(), id));
    }

    @GetMapping("/savings-challenges")
    public ResponseEntity<List<SavingsChallengeService.ChallengeView>> savingsChallenges() {
        return ResponseEntity.ok(savings.list(currentUser.requireCurrentUser()));
    }

    @PostMapping("/savings-challenges")
    public ResponseEntity<SavingsChallengeService.ChallengeView> savingsChallenge(@RequestBody SavingsChallengeService.CreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(savings.create(currentUser.requireCurrentUser(), request));
    }

    @PostMapping("/savings-challenges/{id}/respond")
    public ResponseEntity<SavingsChallengeService.ChallengeView> respond(@PathVariable Long id, @RequestBody Response request) {
        return ResponseEntity.ok(savings.respond(currentUser.requireCurrentUser(), id, request != null && Boolean.TRUE.equals(request.accept())));
    }

    @PostMapping("/friends/room-invites")
    public ResponseEntity<RoomInviteService.InviteResult> invite(@RequestBody RoomInvite request) {
        return ResponseEntity.ok(invites.invite(currentUser.requireCurrentUser(), request == null ? null : request.game(),
                request == null ? null : request.code(), request == null ? null : request.friendIds()));
    }
}
