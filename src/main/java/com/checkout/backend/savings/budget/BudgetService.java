package com.checkout.backend.savings.budget;

import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.notification.center.Notification;
import com.checkout.backend.notification.center.NotificationService;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Los presupuestos por categoria: cuanto se quiere gastar al mes en Comida, en
 * Ocio... y cuanto se lleva gastado. El avance se calcula al vuelo con los
 * gastos del mes (no se guarda: editar o borrar un gasto lo corrige solo).
 *
 * Al anotar un gasto se revisa su categoria: al llegar al 80 % y al 100 % del
 * presupuesto avisa en la campanita, una sola vez por mes y categoria.
 */
@Service
public class BudgetService {

    static final BigDecimal WARNING = new BigDecimal("0.80");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000");

    /** Para los avisos: en espanol y en minuscula dentro de una frase. */
    static final Map<ExpenseCategory, String> NAMES = Map.of(
            ExpenseCategory.FOOD, "Comida", ExpenseCategory.TRANSPORT, "Transporte", ExpenseCategory.SERVICES, "Servicios",
            ExpenseCategory.EDUCATION, "Educación", ExpenseCategory.LEISURE, "Ocio", ExpenseCategory.HEALTH, "Salud",
            ExpenseCategory.OTHER, "Otros");

    private final BudgetRepository budgets;
    private final NotificationService notifications;
    private final Clock clock;

    public BudgetService(BudgetRepository budgets, NotificationService notifications, Clock clock) {
        this.budgets = budgets;
        this.notifications = notifications;
        this.clock = clock;
    }

    /**
     * @param share de 0 en adelante (1 = el presupuesto completo; puede pasarse)
     */
    public record BudgetResponse(ExpenseCategory category, String name, BigDecimal limit, BigDecimal spent,
                                 BigDecimal remaining, BigDecimal share) {
    }

    /** Los presupuestos del usuario con lo gastado en el mes (el actual si no se dice). */
    @Transactional(readOnly = true)
    public List<BudgetResponse> list(User user, YearMonth month) {
        YearMonth m = month == null ? YearMonth.now(clock) : month;
        return budgets.findByUserIdOrderByCategoryAsc(user.getId()).stream()
                .map(budget -> progress(user, budget, m))
                .toList();
    }

    /** Crea o cambia el presupuesto de una categoria. */
    @Transactional
    public BudgetResponse set(User user, ExpenseCategory category, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) >= 0) {
            throw new InvalidRequestException("El presupuesto tiene que ser mayor que 0 y menor que S/ 1,000,000.");
        }
        if (amount.scale() > 2) {
            throw new InvalidRequestException("El presupuesto tiene como mucho 2 decimales.");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Budget budget = budgets.findByUserIdAndCategory(user.getId(), category).orElseGet(() -> {
            Budget created = new Budget();
            created.setUserId(user.getId());
            created.setCategory(category);
            created.setCreatedAt(now);
            return created;
        });
        budget.setMonthlyAmount(amount);
        budget.setUpdatedAt(now);
        budgets.save(budget);
        // Bajar el presupuesto puede dejar el mes ya pasado del 80 % o del 100 %.
        checkAlerts(user, category, LocalDate.now(clock));
        return progress(user, budget, YearMonth.now(clock));
    }

    @Transactional
    public void delete(User user, ExpenseCategory category) {
        Budget budget = budgets.findByUserIdAndCategory(user.getId(), category)
                .orElseThrow(() -> new ResourceNotFoundException("Presupuesto", category));
        budgets.delete(budget);
    }

    /**
     * Revisa el presupuesto de la categoria del gasto en el mes de su fecha, y avisa
     * si cruzo el 80 % o el 100 %. Lo llama ExpenseService al crear o editar un gasto,
     * venga de donde venga (a mano, una frase, WhatsApp, el atajo o un correo).
     */
    @Transactional
    public void checkAlerts(User user, ExpenseCategory category, LocalDate date) {
        budgets.findByUserIdAndCategory(user.getId(), category).ifPresent(budget -> {
            YearMonth month = YearMonth.from(date);
            BudgetResponse now = progress(user, budget, month);
            String name = NAMES.get(category);
            String key = "budget:" + category + ":" + month;
            if (now.share().compareTo(BigDecimal.ONE) >= 0) {
                notifications.notify(user.getId(), Notification.Type.BUDGET,
                        "Llegaste a tu presupuesto de " + name,
                        "Gastaste S/ %s de S/ %s en %s este mes. Lo que sigas gastando ahí ya pasa tu presupuesto."
                                .formatted(money(now.spent()), money(now.limit()), name.toLowerCase()),
                        "/resumen", key + ":100");
            } else if (now.share().compareTo(WARNING) >= 0) {
                notifications.notify(user.getId(), Notification.Type.BUDGET,
                        "Vas en el %d %% de tu presupuesto de %s".formatted(now.share().multiply(BigDecimal.valueOf(100)).intValue(), name),
                        "Te quedan S/ %s de S/ %s para %s este mes."
                                .formatted(money(now.remaining()), money(now.limit()), name.toLowerCase()),
                        "/resumen", key + ":80");
            }
        });
    }

    private BudgetResponse progress(User user, Budget budget, YearMonth month) {
        BigDecimal spent = budgets.spent(user.getId(), budget.getCategory(), month.atDay(1), month.atEndOfMonth());
        BigDecimal limit = budget.getMonthlyAmount();
        BigDecimal share = spent.divide(limit, 4, RoundingMode.HALF_UP);
        BigDecimal remaining = limit.subtract(spent).max(BigDecimal.ZERO);
        return new BudgetResponse(budget.getCategory(), NAMES.get(budget.getCategory()), limit, spent, remaining, share);
    }

    private static String money(BigDecimal amount) {
        // Como se escribe en Peru: S/ 1,250.50 (Locale.US da la coma de miles y el punto decimal).
        return String.format(java.util.Locale.US, "%,.2f", amount);
    }

    /** "FOOD" -> "Comida". */
    public static String categoryName(String category) {
        return NAMES.get(ExpenseCategory.valueOf(category));
    }

}
