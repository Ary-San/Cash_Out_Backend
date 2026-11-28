package com.checkout.backend.savings.split;

import com.checkout.backend.user.service.CurrentUserProvider;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Las cuentas compartidas de la cuenta propia. */
@RestController
@RequestMapping("/split-bills")
public class SplitController {

    private final SplitService splits;
    private final CurrentUserProvider currentUser;

    public SplitController(SplitService splits, CurrentUserProvider currentUser) {
        this.splits = splits;
        this.currentUser = currentUser;
    }

    @GetMapping
    public ResponseEntity<List<SplitService.BillResponse>> list() {
        return ResponseEntity.ok(splits.list(currentUser.requireCurrentUser()));
    }

    /** Lo que hay con cada persona sumando todas las cuentas. */
    @GetMapping("/balances")
    public ResponseEntity<List<SplitService.BalanceResponse>> balances() {
        return ResponseEntity.ok(splits.balances(currentUser.requireCurrentUser()));
    }

    /** Sugerencia para llenar "Dividir" desde la frase ("entre 4 con Ana y Luis"). No guarda nada. */
    @GetMapping("/hint")
    public ResponseEntity<SplitPhrase.Hint> hint(@RequestParam(required = false) String text) {
        currentUser.requireCurrentUser();
        return ResponseEntity.ok(SplitPhrase.read(text));
    }

    /** Las cuentas de mis amigos donde aparezco. */
    @GetMapping("/owed")
    public ResponseEntity<List<SplitService.OwedResponse>> owed() {
        return ResponseEntity.ok(splits.owed(currentUser.requireCurrentUser()));
    }

    /** "Ya te pagué" o "recuerda que me debes", al dueño de la cuenta. */
    @PostMapping("/owed/{partId}/nudge")
    public ResponseEntity<SplitService.OwedResponse> nudge(@PathVariable Long partId) {
        return ResponseEntity.ok(splits.nudge(currentUser.requireCurrentUser(), partId));
    }

    @GetMapping("/{id}")
    public ResponseEntity<SplitService.BillResponse> get(@PathVariable Long id) {
        return ResponseEntity.ok(splits.get(currentUser.requireCurrentUser(), id));
    }

    @PostMapping
    public ResponseEntity<SplitService.BillResponse> create(@RequestBody SplitService.CreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(splits.create(currentUser.requireCurrentUser(), request));
    }

    /** "Me pagó". */
    @PostMapping("/{id}/parts/{partId}/paid")
    public ResponseEntity<SplitService.BillResponse> paid(@PathVariable Long id, @PathVariable Long partId) {
        return ResponseEntity.ok(splits.markPaid(currentUser.requireCurrentUser(), id, partId));
    }

    @DeleteMapping("/{id}/parts/{partId}/paid")
    public ResponseEntity<SplitService.BillResponse> unpaid(@PathVariable Long id, @PathVariable Long partId) {
        return ResponseEntity.ok(splits.markPending(currentUser.requireCurrentUser(), id, partId));
    }

    /** "Ya le pagué mi parte" (cuando pagó otro). */
    @PostMapping("/{id}/settle")
    public ResponseEntity<SplitService.BillResponse> settle(@PathVariable Long id) {
        return ResponseEntity.ok(splits.settle(currentUser.requireCurrentUser(), id));
    }

    @DeleteMapping("/{id}/settle")
    public ResponseEntity<SplitService.BillResponse> unsettle(@PathVariable Long id) {
        return ResponseEntity.ok(splits.unsettle(currentUser.requireCurrentUser(), id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        splits.delete(currentUser.requireCurrentUser(), id);
        return ResponseEntity.noContent().build();
    }
}
