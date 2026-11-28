package com.checkout.backend.assistant.detected;

import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.detected.DetectedMovement.Status;
import com.checkout.backend.assistant.dto.ConfirmDraftRequest;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.savings.expense.repository.ExpenseRepository;
import com.checkout.backend.savings.service.SavingsService;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * El registro automatico: un aviso que llega solo (correo del banco, atajo del
 * iPhone) se registra como gasto o ingreso sin que la persona lo confirme. Despues lo
 * puede editar o eliminar como cualquier movimiento.
 *
 * <p>Se queda en la bandeja para revisar solo lo que registrarlo podria hacer mal: que
 * parezca algo ya anotado a mano o el mismo pago por otra fuente, que no alcance el
 * saldo registrado, o un pago en dolares sin tipo de cambio todavia.
 */
@Component
public class AutoRegistration {

    /** Avisos que no se registran solos: podrian duplicar algo. */
    private static final Set<String> HOLD = Set.of("POSSIBLE_MANUAL_DUPLICATE", "POSSIBLE_SAME_PAYMENT");
    static final String NO_BALANCE = "INSUFFICIENT_BALANCE";

    private final DetectedService detected;
    private final SavingsService savings;
    private final UserRepository users;
    private final ExpenseRepository expenses;
    private final Clock clock;
    @org.springframework.beans.factory.annotation.Autowired
    private DetectedMovementRepository notices;
    @org.springframework.beans.factory.annotation.Autowired
    private com.checkout.backend.savings.repository.SavingsRepository savingsRows;
    @org.springframework.beans.factory.annotation.Autowired
    private com.checkout.backend.savings.income.repository.IncomeRepository incomes;
    private final boolean enabled;

    public AutoRegistration(DetectedService detected, SavingsService savings, UserRepository users, ExpenseRepository expenses, Clock clock,
                            @Value("${detected.auto-register:true}") boolean enabled) {
        this.detected = detected;
        this.savings = savings;
        this.users = users;
        this.expenses = expenses;
        this.clock = clock;
        this.enabled = enabled;
    }

    /**
     * Registra el aviso si se puede. Corre dentro de la misma transaccion del ingreso
     * del aviso (que ya bloqueo el ahorro), asi que todo lo que podria fallar se revisa
     * antes: si algo falla, no se registra y queda en la bandeja.
     *
     * @return true si quedo registrado
     */
    public boolean register(DetectedMovement notice) {
        if (!enabled || notice.getStatus() != Status.PENDING || notice.getAmount() == null || notice.getAmount().signum() <= 0) {
            return false;
        }
        List<String> warnings = notice.getWarnings() == null || notice.getWarnings().isBlank()
                ? new ArrayList<>() : new ArrayList<>(Arrays.asList(notice.getWarnings().split(",")));
        if (warnings.stream().anyMatch(HOLD::contains)) return false;
        boolean usd = "USD".equals(notice.getCurrency());
        // Lo registrado va en soles: un pago en dolares sin tipo de cambio espera a tenerlo.
        BigDecimal soles = usd ? notice.getAmountPen() : notice.getAmount();
        if (soles == null || soles.signum() <= 0) return false;
        User user = users.findById(notice.getUserId()).orElse(null);
        if (user == null) return false;
        Kind kind = "INCOME".equals(notice.getKind()) ? Kind.INCOME : Kind.EXPENSE;
        if (kind == Kind.EXPENSE && soles.compareTo(savings.availableBalance(user)) > 0) {
            // El saldo que lleva la persona no alcanza: registrarlo fallaria. Queda para revisar, con el porque.
            if (!warnings.contains(NO_BALANCE)) warnings.add(NO_BALANCE);
            notice.setWarnings(String.join(",", warnings));
            return false;
        }
        LocalDate today = LocalDate.now(clock);
        LocalDate date = notice.getOccurredAt().toLocalDate().isAfter(today) ? today : notice.getOccurredAt().toLocalDate();
        ExpenseCategory category = kind == Kind.EXPENSE ? category(notice.getCategory()) : null;
        detected.confirm(user, notice.getId(), new ConfirmDraftRequest(kind, soles, date, notice.getDescription(), category, null, null, false,
                usd ? "USD" : null, usd ? notice.getAmount() : null));
        return true;
    }

    /**
     * Los avisos que quedaron en la bandeja de antes (cuando habia que confirmar uno por
     * uno, o de un pago en dolares que ya tiene tipo de cambio): se registran ahora, menos
     * los que se parecen a algo anotado a mano despues.
     *
     * @return cuantos se registraron
     */
    @org.springframework.transaction.annotation.Transactional
    public int registerPending(User user) {
        if (!enabled) return 0;
        savingsRows.findByUserIdForUpdate(user.getId());
        int registered = 0;
        List<DetectedMovement> pending = new ArrayList<>(notices.findByUserIdAndStatusInOrderByOccurredAtDesc(user.getId(), List.of(Status.PENDING)));
        java.util.Collections.reverse(pending);
        for (DetectedMovement notice : pending) {
            BigDecimal soles = "USD".equals(notice.getCurrency()) ? notice.getAmountPen() : notice.getAmount();
            if (soles != null && notice.getOccurredAt() != null) {
                LocalDate day = notice.getOccurredAt().toLocalDate();
                boolean manual = "INCOME".equals(notice.getKind()) ? incomes.existsByUserIdAndAmountAndDate(user.getId(), soles, day)
                        : expenses.existsByUserIdAndAmountAndDate(user.getId(), soles, day);
                if (manual) {
                    String w = notice.getWarnings() == null || notice.getWarnings().isBlank() ? "" : notice.getWarnings() + ",";
                    if (!w.contains("POSSIBLE_MANUAL_DUPLICATE")) notice.setWarnings(w + "POSSIBLE_MANUAL_DUPLICATE");
                    continue;
                }
            }
            // Un aviso que antes no alcanzaba el saldo se vuelve a probar: quiza ya hay ingresos nuevos.
            if (notice.getWarnings() != null && notice.getWarnings().contains(NO_BALANCE)) {
                notice.setWarnings(Arrays.stream(notice.getWarnings().split(",")).filter(x -> !NO_BALANCE.equals(x))
                        .reduce((a, b) -> a + "," + b).orElse(null));
            }
            if (register(notice)) registered++;
        }
        return registered;
    }

    /**
     * Lo que se averiguo despues de registrar (que servicio se pago, que se compro): va
     * al aviso y, si ya se registro, tambien al gasto. Solo si la persona no lo cambio:
     * una descripcion o categoria editadas a mano no se pisan.
     */
    public void refine(DetectedMovement notice, String description, String category) {
        String oldDescription = notice.getDescription();
        String oldCategory = notice.getCategory();
        if (description != null) notice.setDescription(description.length() > 255 ? description.substring(0, 255) : description);
        if (category != null) notice.setCategory(category);
        if (notice.getStatus() != Status.CONFIRMED || notice.getExpenseId() == null) return;
        expenses.findById(notice.getExpenseId()).ifPresent(expense -> {
            if (description != null && Objects.equals(expense.getDescription(), oldDescription)) expense.setDescription(notice.getDescription());
            if (category != null && expense.getCategory() != null && expense.getCategory().name().equals(oldCategory)) {
                expense.setCategory(category(category));
            }
        });
    }

    /** Lo que se averiguo despues sirve si el aviso sigue en la bandeja o se registro solo. */
    public static boolean refinable(DetectedMovement notice) {
        return notice.getStatus() == Status.PENDING || notice.getStatus() == Status.CONFIRMED;
    }

    private static ExpenseCategory category(String name) {
        try {
            return name == null ? ExpenseCategory.OTHER : ExpenseCategory.valueOf(name);
        } catch (IllegalArgumentException e) {
            return ExpenseCategory.OTHER;
        }
    }
}
