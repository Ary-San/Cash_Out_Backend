package com.checkout.backend.ai.recap;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.user.service.CurrentUserProvider;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** "Tu mes en Cash-Out": las cifras del mes y, si ya se pidio, el resumen escrito por Claude. */
@RestController
@RequestMapping("/recaps")
public class MonthlyRecapController {

    private final MonthlyRecapService recaps;
    private final CurrentUserProvider currentUser;

    public MonthlyRecapController(MonthlyRecapService recaps, CurrentUserProvider currentUser) {
        this.recaps = recaps;
        this.currentUser = currentUser;
    }

    /** @param month YYYY-MM; el actual si falta */
    @GetMapping
    public ResponseEntity<MonthlyRecapService.RecapView> get(@RequestParam(required = false) String month) {
        return ResponseEntity.ok(recaps.get(currentUser.requireCurrentUser(), parse(month)));
    }

    @PostMapping
    public ResponseEntity<MonthlyRecapService.RecapView> generate(@RequestParam(required = false) String month) {
        return ResponseEntity.ok(recaps.generate(currentUser.requireCurrentUser(), parse(month)));
    }

    private static YearMonth parse(String month) {
        try {
            return month == null || month.isBlank() ? null : YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new InvalidRequestException("El mes tiene que ser YYYY-MM.");
        }
    }
}
