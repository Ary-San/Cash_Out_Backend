package com.checkout.backend.social;

import com.checkout.backend.user.service.CurrentUserProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Amigos, la tarjeta social y el ranking semanal. */
@RestController
@RequestMapping("/friends")
public class FriendController {

    private final FriendService friends;
    private final CurrentUserProvider currentUser;

    public FriendController(FriendService friends, CurrentUserProvider currentUser) {
        this.friends = friends;
        this.currentUser = currentUser;
    }

    public record CodeRequest(String code) {
    }

    public record VisibilityRequest(Boolean visible) {
    }

    /** Mi codigo, si mi tarjeta es visible y como la ven mis amigos. */
    @GetMapping("/me")
    public ResponseEntity<FriendService.MeResponse> me() {
        return ResponseEntity.ok(friends.me(currentUser.requireCurrentUser()));
    }

    @PutMapping("/me/visibility")
    public ResponseEntity<FriendService.MeResponse> visibility(@RequestBody VisibilityRequest request) {
        return ResponseEntity.ok(friends.setVisible(currentUser.requireCurrentUser(), request == null || !Boolean.FALSE.equals(request.visible())));
    }

    @GetMapping
    public ResponseEntity<FriendService.FriendsResponse> list() {
        return ResponseEntity.ok(friends.list(currentUser.requireCurrentUser()));
    }

    @GetMapping("/ranking")
    public ResponseEntity<FriendService.Ranking> ranking() {
        return ResponseEntity.ok(friends.ranking(currentUser.requireCurrentUser()));
    }

    @PostMapping("/requests")
    public ResponseEntity<FriendService.FriendsResponse> request(@RequestBody CodeRequest request) {
        return ResponseEntity.ok(friends.request(currentUser.requireCurrentUser(), request == null ? null : request.code()));
    }

    @PostMapping("/requests/{id}/accept")
    public ResponseEntity<FriendService.FriendsResponse> accept(@PathVariable Long id) {
        return ResponseEntity.ok(friends.accept(currentUser.requireCurrentUser(), id));
    }

    @PostMapping("/requests/{id}/reject")
    public ResponseEntity<FriendService.FriendsResponse> reject(@PathVariable Long id) {
        return ResponseEntity.ok(friends.reject(currentUser.requireCurrentUser(), id));
    }

    @GetMapping("/{userId}/card")
    public ResponseEntity<FriendService.Card> card(@PathVariable Long userId) {
        return ResponseEntity.ok(friends.friendCard(currentUser.requireCurrentUser(), userId));
    }

    /** Eliminar a un amigo o cancelar una solicitud que mande. */
    @DeleteMapping("/{userId}")
    public ResponseEntity<FriendService.FriendsResponse> remove(@PathVariable Long userId) {
        return ResponseEntity.ok(friends.remove(currentUser.requireCurrentUser(), userId));
    }

    @PostMapping("/{userId}/block")
    public ResponseEntity<FriendService.FriendsResponse> block(@PathVariable Long userId) {
        return ResponseEntity.ok(friends.block(currentUser.requireCurrentUser(), userId));
    }
}
