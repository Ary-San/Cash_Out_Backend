package com.checkout.backend.savings.budget;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.user.service.CurrentUserProvider;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Los presupuestos por categoria de la cuenta propia. */
@RestController
@RequestMapping("/budgets")
public class BudgetController {

    private final BudgetService budgets;
    private final CurrentUserProvider currentUser;

    public BudgetController(BudgetService budgets, CurrentUserProvider currentUser) {
        this.budgets = budgets;
        this.currentUser = currentUser;
    }

    public record BudgetRequest(BigDecimal amount) {
    }

    /** @param month YYYY-MM; el actual si falta */
    @GetMapping
    public ResponseEntity<List<BudgetService.BudgetResponse>> list(@RequestParam(required = false) String month) {
        YearMonth m;
        try {
            m = month == null || month.isBlank() ? null : YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new InvalidRequestException("El mes tiene que ser YYYY-MM.");
        }
        return ResponseEntity.ok(budgets.list(currentUser.requireCurrentUser(), m));
    }

    @PutMapping("/{category}")
    public ResponseEntity<BudgetService.BudgetResponse> set(@PathVariable String category, @RequestBody BudgetRequest request) {
        return ResponseEntity.ok(budgets.set(currentUser.requireCurrentUser(), category(category), request.amount()));
    }

    @DeleteMapping("/{category}")
    public ResponseEntity<Void> delete(@PathVariable String category) {
        budgets.delete(currentUser.requireCurrentUser(), category(category));
        return ResponseEntity.noContent().build();
    }

    private static ExpenseCategory category(String raw) {
        try {
            return ExpenseCategory.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException("Categoría", raw);
        }
    }

}
