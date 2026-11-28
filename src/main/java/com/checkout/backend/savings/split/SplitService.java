package com.checkout.backend.savings.split;

import com.checkout.backend.exceptions.DuplicateResourceException;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.savings.budget.BudgetService;
import com.checkout.backend.savings.expense.dto.ExpenseRequest;
import com.checkout.backend.savings.expense.model.Expense;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.savings.expense.repository.ExpenseRepository;
import com.checkout.backend.savings.expense.service.ExpenseService;
import com.checkout.backend.savings.income.dto.IncomeRequest;
import com.checkout.backend.savings.income.repository.IncomeRepository;
import com.checkout.backend.savings.income.service.IncomeService;
import com.checkout.backend.savings.split.SplitPart.Status;
import com.checkout.backend.social.FriendService;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las cuentas compartidas con personas de fuera de la app.
 *
 * Contabilidad acordada: si pague yo, el gasto se anota completo y cada "me pago"
 * crea un ingreso de reembolso, asi el saldo de la app cuadra con el del banco. Si
 * pago otro, no hay gasto hasta que le devuelvo mi parte: entonces se anota solo esa.
 */
@Service
public class SplitService {

    public enum Mode { EQUAL, AMOUNT, PERCENT }

    static final int MAX_PEOPLE = 20;
    private static final BigDecimal MAX_TOTAL = new BigDecimal("1000000");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM");

    private final SplitBillRepository bills;
    private final ExpenseRepository expenses;
    private final IncomeRepository incomes;
    private final ExpenseService expenseService;
    private final IncomeService incomeService;
    private final FriendService friends;
    private final Clock clock;

    public SplitService(SplitBillRepository bills, ExpenseRepository expenses, IncomeRepository incomes,
                        ExpenseService expenseService, IncomeService incomeService, FriendService friends, Clock clock) {
        this.friends = friends;
        this.bills = bills;
        this.expenses = expenses;
        this.incomes = incomes;
        this.expenseService = expenseService;
        this.incomeService = incomeService;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- contratos

    /**
     * @param amount  solo con mode AMOUNT: lo que le toca a esta persona
     * @param percent solo con mode PERCENT
     */
    public record PersonRequest(String name, String phone, BigDecimal amount, BigDecimal percent, Long friendUserId) {
    }

    /**
     * Con expenseId se divide un gasto ya anotado (total, categoria y fecha salen de el, y lo
     * pague yo). Sin el, si pague yo, se anota el gasto completo salvo registerExpense=false.
     *
     * @param includeMe  si yo tambien tengo parte (casi siempre; no, si pague por otros)
     * @param payerIndex cuando no pague yo: cual de las personas pago
     */
    public record CreateRequest(String title, ExpenseCategory category, BigDecimal total, LocalDate date,
                                Boolean paidByMe, Integer payerIndex, Mode mode, Boolean includeMe,
                                List<PersonRequest> people, Long expenseId, Boolean registerExpense) {
    }

    /** @param reminderUrl el link de WhatsApp con el recordatorio listo; null sin telefono o ya pagado */
    /** @param friend si es un amigo de la app (la ve en su app y puede avisar que ya pago) */
    public record PartResponse(Long id, String name, String phone, BigDecimal share, boolean payer, Status status,
                               LocalDateTime paidAt, String reminderUrl, boolean friend) {
    }

    /**
     * Una cuenta de un amigo donde aparezco: I_OWE si el pago y me toca devolverle;
     * OWES_ME si pague yo y el me debe su parte.
     */
    public record OwedResponse(Long partId, Long billId, String title, LocalDate date, String ownerName, BigDecimal amount,
                               String kind, boolean settled, boolean canNudge) {
    }

    /**
     * @param pending lo que falta: cuanto me deben (pague yo) o cuanto debo (pago otro)
     * @param settled pago otro y ya le devolvi mi parte
     */
    public record BillResponse(Long id, String title, ExpenseCategory category, String categoryName, BigDecimal total,
                               BigDecimal myShare, boolean paidByMe, LocalDate date, Long expenseId, boolean settled,
                               BigDecimal pending, List<PartResponse> parts) {
    }

    /** Lo que hay con una persona sumando todas las cuentas: net > 0, me debe; net < 0, le debo. */
    public record BalanceResponse(String name, String phone, BigDecimal owesMe, BigDecimal iOwe, BigDecimal net,
                                  int bills, String reminderUrl) {
    }

    // ---------------------------------------------------------------- lectura

    @Transactional(readOnly = true)
    public List<BillResponse> list(User user) {
        return bills.findByUserIdOrderByBillDateDescIdDesc(user.getId()).stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public BillResponse get(User user, Long id) {
        return toResponse(owned(user, id));
    }

    /** Los saldos netos por persona, de mayor a menor deuda. La misma persona se junta por telefono o por nombre. */
    @Transactional(readOnly = true)
    public List<BalanceResponse> balances(User user) {
        Map<String, BigDecimal[]> sums = new LinkedHashMap<>();
        Map<String, SplitPart> who = new LinkedHashMap<>();
        Map<String, Integer> count = new LinkedHashMap<>();
        for (SplitBill bill : bills.findByUserIdOrderByBillDateDescIdDesc(user.getId())) {
            for (SplitPart part : bill.getParts()) {
                BigDecimal owesMe = bill.isPaidByMe() && part.getStatus() == Status.PENDING ? part.getShare() : BigDecimal.ZERO;
                BigDecimal iOwe = !bill.isPaidByMe() && part.isPayer() && bill.getSettledAt() == null ? bill.getMyShare() : BigDecimal.ZERO;
                if (owesMe.signum() == 0 && iOwe.signum() == 0) {
                    continue;
                }
                String key = personKey(part);
                who.putIfAbsent(key, part);
                if (part.getPhone() != null) {
                    who.put(key, part);
                }
                BigDecimal[] s = sums.computeIfAbsent(key, k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
                s[0] = s[0].add(owesMe);
                s[1] = s[1].add(iOwe);
                count.merge(key, 1, Integer::sum);
            }
        }
        return sums.entrySet().stream().map(e -> {
            SplitPart part = who.get(e.getKey());
            BigDecimal net = e.getValue()[0].subtract(e.getValue()[1]);
            String reminder = net.signum() > 0 && part.getPhone() != null
                    ? whatsApp(part.getPhone(), "Hola " + firstName(part.getName()) + ", te escribo por lo pendiente de las cuentas: "
                    + money(net) + ". ¡Gracias! 🙂")
                    : null;
            return new BalanceResponse(part.getName(), part.getPhone(), e.getValue()[0], e.getValue()[1], net,
                    count.get(e.getKey()), reminder);
        }).sorted((a, b) -> b.net().abs().compareTo(a.net().abs())).toList();
    }

    // ---------------------------------------------------------------- escritura

    @Transactional
    public BillResponse create(User user, CreateRequest request) {
        if (request == null) {
            throw new InvalidRequestException("Faltan los datos de la cuenta.");
        }
        List<PersonRequest> people = request.people() == null ? List.of() : request.people();
        if (people.isEmpty() || people.size() > MAX_PEOPLE) {
            throw new InvalidRequestException("Agrega entre 1 y " + MAX_PEOPLE + " personas con quienes dividir.");
        }

        SplitBill bill = new SplitBill();
        bill.setUserId(user.getId());
        bill.setCreatedAt(LocalDateTime.now(clock));
        boolean registerExpense;
        if (request.expenseId() != null) {
            Expense expense = expenses.findByIdAndUserId(request.expenseId(), user.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("Gasto", request.expenseId()));
            if (bills.existsByUserIdAndExpenseId(user.getId(), expense.getId())) {
                throw new DuplicateResourceException("Ese gasto ya está dividido.");
            }
            bill.setExpenseId(expense.getId());
            bill.setTotal(expense.getAmount());
            bill.setCategory(expense.getCategory());
            bill.setBillDate(expense.getDate());
            bill.setPaidByMe(true);
            bill.setTitle(title(request.title() != null && !request.title().isBlank() ? request.title()
                    : expense.getDescription() != null && !expense.getDescription().isBlank() ? expense.getDescription()
                    : BudgetService.categoryName(expense.getCategory().name())));
            registerExpense = false;
        } else {
            BigDecimal total = request.total();
            if (total == null || total.signum() <= 0 || total.compareTo(MAX_TOTAL) >= 0 || total.scale() > 2) {
                throw new InvalidRequestException("El total tiene que ser mayor que 0, menor que S/ 1,000,000 y con hasta 2 decimales.");
            }
            LocalDate today = LocalDate.now(clock);
            LocalDate date = request.date() == null ? today : request.date();
            if (date.isAfter(today)) {
                throw new InvalidRequestException("La fecha no puede ser futura.");
            }
            bill.setTotal(total.setScale(2, RoundingMode.UNNECESSARY));
            bill.setCategory(request.category() == null ? ExpenseCategory.FOOD : request.category());
            bill.setBillDate(date);
            bill.setPaidByMe(request.paidByMe() == null || request.paidByMe());
            bill.setTitle(title(request.title()));
            registerExpense = bill.isPaidByMe() && !Boolean.FALSE.equals(request.registerExpense());
        }

        boolean includeMe = !Boolean.FALSE.equals(request.includeMe());
        if (!bill.isPaidByMe() && !includeMe) {
            throw new InvalidRequestException("Si pagó otra persona, tú tienes que tener una parte.");
        }
        List<SplitPart> parts = new ArrayList<>();
        java.util.Set<Long> friendIds = new java.util.HashSet<>();
        for (PersonRequest person : people) {
            SplitPart part = new SplitPart();
            if (person.friendUserId() != null) {
                friends.requireFriend(user, person.friendUserId());
                if (!friendIds.add(person.friendUserId())) {
                    throw new InvalidRequestException("Un mismo amigo está dos veces en la cuenta.");
                }
                part.setFriendUserId(person.friendUserId());
                part.setName(name(person.name() == null || person.name().isBlank() ? friends.nameOf(person.friendUserId()) : person.name()));
            } else {
                part.setName(name(person.name()));
            }
            part.setPhone(phone(person.phone()));
            parts.add(part);
        }
        long myCents = shares(bill.getTotal(), request.mode() == null ? Mode.EQUAL : request.mode(), includeMe, people, parts);
        bill.setMyShare(BigDecimal.valueOf(myCents, 2));
        if (!bill.isPaidByMe()) {
            Integer index = request.payerIndex();
            if (index == null || index < 0 || index >= parts.size()) {
                throw new InvalidRequestException("Elige quién pagó la cuenta.");
            }
            if (myCents == 0) {
                throw new InvalidRequestException("Si pagó otra persona, tu parte tiene que ser mayor que 0.");
            }
            parts.get(index).setPayer(true);
        }
        bill.getParts().addAll(parts);

        if (registerExpense) {
            ExpenseRequest expense = ExpenseRequest.builder().category(bill.getCategory()).amount(bill.getTotal())
                    .date(bill.getBillDate()).description(bill.getTitle()).build();
            bill.setExpenseId(expenseService.create(user, expense).getId());
        }
        SplitBill saved = bills.save(bill);
        for (SplitPart part : saved.getParts()) {
            if (part.getFriendUserId() == null) continue;
            String body = saved.isPaidByMe()
                    ? "Te toca " + money(part.getShare()) + ". Cuando le pagues, avísale desde Cuentas compartidas."
                    : part.isPayer() ? "Pagaste tú: te debe " + money(saved.getMyShare()) + "." : "Pagó otra persona de la cuenta.";
            friends.notifyFriend(part.getFriendUserId(), user.getName() + " dividió «" + saved.getTitle() + "» contigo", body,
                    "/cuentas-compartidas", "split:" + part.getId());
        }
        return toResponse(saved);
    }

    /** "Me pagó": la parte queda pagada y entra el ingreso "Reembolso de Ana". */
    @Transactional
    public BillResponse markPaid(User user, Long billId, Long partId) {
        SplitBill bill = owned(user, billId);
        SplitPart part = part(bill, partId);
        if (!bill.isPaidByMe()) {
            throw new InvalidRequestException("Esta cuenta la pagó otra persona: lo que se marca es tu parte.");
        }
        if (part.getStatus() == Status.PAID) {
            return toResponse(bill);
        }
        if (part.getShare().signum() > 0) {
            IncomeRequest income = IncomeRequest.builder().amount(part.getShare()).source(cut("Reembolso de " + part.getName(), 100))
                    .date(LocalDate.now(clock)).description(cut(bill.getTitle(), 255)).build();
            part.setReimbursementIncomeId(incomeService.create(user, income).getId());
        }
        part.setStatus(Status.PAID);
        part.setPaidAt(LocalDateTime.now(clock));
        if (part.getFriendUserId() != null) {
            friends.notifyFriend(part.getFriendUserId(), user.getName() + " confirmó tu pago",
                    money(part.getShare()) + " de «" + bill.getTitle() + "». ¡Cuentas claras!", "/cuentas-compartidas", "split-paid:" + part.getId());
        }
        return toResponse(bill);
    }

    /** Deshacer el "me pagó": se borra el reembolso (si sigue existiendo) y vuelve a pendiente. */
    @Transactional
    public BillResponse markPending(User user, Long billId, Long partId) {
        SplitBill bill = owned(user, billId);
        SplitPart part = part(bill, partId);
        if (part.getStatus() == Status.PENDING) {
            return toResponse(bill);
        }
        Long income = part.getReimbursementIncomeId();
        if (income != null && incomes.findByIdAndUserId(income, user.getId()).isPresent()) {
            incomeService.delete(user, income);
        }
        part.setReimbursementIncomeId(null);
        part.setStatus(Status.PENDING);
        part.setPaidAt(null);
        return toResponse(bill);
    }

    /** Pagó otro y ya le devolví mi parte: se anota el gasto de mi parte. */
    @Transactional
    public BillResponse settle(User user, Long billId) {
        SplitBill bill = owned(user, billId);
        if (bill.isPaidByMe()) {
            throw new InvalidRequestException("Esta cuenta la pagaste tú: marca lo que te devuelve cada uno.");
        }
        if (bill.getSettledAt() != null) {
            return toResponse(bill);
        }
        String payer = bill.getParts().stream().filter(SplitPart::isPayer).map(SplitPart::getName).findFirst().orElse("otra persona");
        ExpenseRequest expense = ExpenseRequest.builder().category(bill.getCategory()).amount(bill.getMyShare())
                .date(LocalDate.now(clock)).description(cut("Mi parte de " + bill.getTitle() + " (pagó " + payer + ")", 255)).build();
        bill.setSettledExpenseId(expenseService.create(user, expense).getId());
        bill.setSettledAt(LocalDateTime.now(clock));
        return toResponse(bill);
    }

    @Transactional
    public BillResponse unsettle(User user, Long billId) {
        SplitBill bill = owned(user, billId);
        Long expense = bill.getSettledExpenseId();
        if (expense != null && expenses.findByIdAndUserId(expense, user.getId()).isPresent()) {
            expenseService.delete(user, expense);
        }
        bill.setSettledExpenseId(null);
        bill.setSettledAt(null);
        return toResponse(bill);
    }

    /** Las cuentas de mis amigos donde aparezco como su amigo de la app. */
    @Transactional(readOnly = true)
    public List<OwedResponse> owed(User user) {
        LocalDateTime dayAgo = LocalDateTime.now(clock).minusDays(1);
        List<OwedResponse> result = new ArrayList<>();
        for (SplitBill bill : bills.findWithFriend(user.getId())) {
            for (SplitPart part : bill.getParts()) {
                if (!user.getId().equals(part.getFriendUserId())) continue;
                boolean iOwe = bill.isPaidByMe();
                if (!iOwe && !part.isPayer()) continue;
                boolean settled = iOwe ? part.getStatus() == Status.PAID : bill.getSettledAt() != null;
                result.add(new OwedResponse(part.getId(), bill.getId(), bill.getTitle(), bill.getBillDate(), friends.nameOf(bill.getUserId()),
                        iOwe ? part.getShare() : bill.getMyShare(), iOwe ? "I_OWE" : "OWES_ME", settled,
                        !settled && (part.getNudgedAt() == null || part.getNudgedAt().isBefore(dayAgo))));
            }
        }
        return result;
    }

    /**
     * El amigo avisa: "ya te pagué" (I_OWE) o "recuerda que me debes" (OWES_ME). Una vez al
     * dia por parte. Marcar el pago sigue siendo del dueño de la cuenta ("Me pagó").
     */
    @Transactional
    public OwedResponse nudge(User user, Long partId) {
        OwedResponse current = owed(user).stream().filter(o -> o.partId().equals(partId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Cuenta compartida", partId));
        if (current.settled()) {
            throw new InvalidRequestException("Esta cuenta ya está saldada.");
        }
        if (!current.canNudge()) {
            throw new InvalidRequestException("Ya le avisaste hoy. Mañana puedes volver a hacerlo.");
        }
        SplitBill bill = bills.findById(current.billId()).orElseThrow();
        SplitPart part = part(bill, partId);
        part.setNudgedAt(LocalDateTime.now(clock));
        String key = "split-nudge:" + part.getId() + ":" + part.getNudgedAt().toLocalDate();
        if ("I_OWE".equals(current.kind())) {
            friends.notifyFriend(bill.getUserId(), user.getName() + " dice que ya te pagó",
                    money(part.getShare()) + " de «" + bill.getTitle() + "». Si te llegó, márcalo con «Me pagó».", "/cuentas-compartidas", key);
        } else {
            friends.notifyFriend(bill.getUserId(), user.getName() + " te recuerda lo de «" + bill.getTitle() + "»",
                    "Le debes " + money(bill.getMyShare()) + ".", "/cuentas-compartidas", key);
        }
        return new OwedResponse(current.partId(), current.billId(), current.title(), current.date(), current.ownerName(),
                current.amount(), current.kind(), false, false);
    }

    /** Borra la cuenta compartida. Los gastos e ingresos que creo quedan: son movimientos reales. */
    @Transactional
    public void delete(User user, Long billId) {
        bills.delete(owned(user, billId));
    }

    // ---------------------------------------------------------------- reglas

    /**
     * Reparte el total en centimos y devuelve mi parte. Lo que no se puede repartir
     * exacto (el centimo que sobra) va a las primeras partes, empezando por la mia.
     */
    static long shares(BigDecimal total, Mode mode, boolean includeMe, List<PersonRequest> people, List<SplitPart> parts) {
        long cents = total.movePointRight(2).longValueExact();
        long[] each = new long[people.size()];
        long mine;
        switch (mode) {
            case EQUAL -> {
                int n = people.size() + (includeMe ? 1 : 0);
                long base = cents / n;
                long rest = cents % n;
                int slot = 0;
                mine = 0;
                if (includeMe) {
                    mine = base + (slot++ < rest ? 1 : 0);
                }
                for (int i = 0; i < each.length; i++) {
                    each[i] = base + (slot++ < rest ? 1 : 0);
                }
            }
            case AMOUNT -> {
                long sum = 0;
                for (int i = 0; i < each.length; i++) {
                    BigDecimal amount = people.get(i).amount();
                    if (amount == null || amount.signum() <= 0 || amount.scale() > 2) {
                        throw new InvalidRequestException("Pon cuánto le toca a " + parts.get(i).getName() + " (con hasta 2 decimales).");
                    }
                    each[i] = amount.movePointRight(2).longValueExact();
                    sum += each[i];
                }
                mine = cents - sum;
                if (mine < 0 || (!includeMe && mine != 0)) {
                    throw new InvalidRequestException("Las partes suman " + money(BigDecimal.valueOf(sum, 2)) + " y el total es "
                            + money(total) + ".");
                }
            }
            case PERCENT -> {
                long sum = 0;
                BigDecimal percents = BigDecimal.ZERO;
                for (int i = 0; i < each.length; i++) {
                    BigDecimal percent = people.get(i).percent();
                    if (percent == null || percent.signum() <= 0 || percent.compareTo(HUNDRED) > 0 || percent.scale() > 2) {
                        throw new InvalidRequestException("Pon el porcentaje de " + parts.get(i).getName() + " (de 0 a 100).");
                    }
                    percents = percents.add(percent);
                    each[i] = total.multiply(percent).divide(HUNDRED, 2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
                    sum += each[i];
                }
                int cmp = percents.compareTo(HUNDRED);
                if (cmp > 0 || (!includeMe && cmp != 0)) {
                    throw new InvalidRequestException("Los porcentajes suman " + percents.stripTrailingZeros().toPlainString()
                            + " %" + (includeMe ? ": tienen que dejar algo para ti." : " y tienen que sumar 100 %."));
                }
                mine = cents - sum;
                if (!includeMe) {
                    each[0] += mine;
                    mine = 0;
                }
                if (mine < 0) {
                    throw new InvalidRequestException("Los porcentajes se pasan del total.");
                }
            }
            default -> throw new IllegalStateException();
        }
        for (int i = 0; i < each.length; i++) {
            parts.get(i).setShare(BigDecimal.valueOf(each[i], 2));
        }
        return mine;
    }

    /** Solo digitos y con codigo de pais: "987 654 321" es 51987654321. */
    static String phone(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String digits = raw.replaceAll("[\\s().+-]", "");
        if (!digits.matches("\\d{9,15}")) {
            throw new InvalidRequestException("El teléfono " + raw.strip() + " no es válido: usa solo números, por ejemplo 987654321.");
        }
        return digits.length() == 9 && digits.startsWith("9") ? "51" + digits : digits;
    }

    private static String name(String raw) {
        String clean = raw == null ? "" : raw.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
        if (clean.isEmpty() || clean.length() > 60) {
            throw new InvalidRequestException("Cada persona necesita un nombre de hasta 60 letras.");
        }
        return clean;
    }

    private static String title(String raw) {
        String clean = raw == null ? "" : raw.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
        if (clean.isEmpty()) {
            throw new InvalidRequestException("Ponle un nombre a la cuenta, por ejemplo «Cena del sábado».");
        }
        return cut(clean, 80);
    }

    /** La misma persona en varias cuentas: por su telefono, o por su nombre sin tildes ni mayusculas. */
    static String personKey(SplitPart part) {
        if (part.getPhone() != null) {
            return "tel:" + part.getPhone();
        }
        String plain = Normalizer.normalize(part.getName(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return "nom:" + plain.toLowerCase(Locale.ROOT);
    }

    private static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String firstName(String name) {
        return name.split(" ")[0];
    }

    static String money(BigDecimal amount) {
        return "S/ " + String.format(Locale.US, "%,.2f", amount);
    }

    private static String whatsApp(String phone, String text) {
        return "https://wa.me/" + phone + "?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private SplitBill owned(User user, Long id) {
        return bills.findByIdAndUserId(id, user.getId()).orElseThrow(() -> new ResourceNotFoundException("Cuenta compartida", id));
    }

    private static SplitPart part(SplitBill bill, Long partId) {
        return bill.getParts().stream().filter(p -> p.getId().equals(partId)).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Persona de la cuenta", partId));
    }

    private BillResponse toResponse(SplitBill bill) {
        List<PartResponse> parts = bill.getParts().stream().map(part -> {
            boolean owes = bill.isPaidByMe() && part.getStatus() == Status.PENDING && part.getShare().signum() > 0;
            String reminder = owes && part.getPhone() != null
                    ? whatsApp(part.getPhone(), "Hola " + firstName(part.getName()) + ", quedó pendiente " + money(part.getShare())
                    + " de " + bill.getTitle() + " del " + bill.getBillDate().format(DAY) + ". ¡Gracias! 🙂")
                    : null;
            return new PartResponse(part.getId(), part.getName(), part.getPhone(), part.getShare(), part.isPayer(),
                    part.getStatus(), part.getPaidAt(), reminder, part.getFriendUserId() != null);
        }).toList();
        BigDecimal pending = bill.isPaidByMe()
                ? bill.getParts().stream().filter(p -> p.getStatus() == Status.PENDING).map(SplitPart::getShare)
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                : bill.getSettledAt() == null ? bill.getMyShare() : BigDecimal.ZERO;
        return new BillResponse(bill.getId(), bill.getTitle(), bill.getCategory(), BudgetService.categoryName(bill.getCategory().name()),
                bill.getTotal(), bill.getMyShare(), bill.isPaidByMe(), bill.getBillDate(), bill.getExpenseId(),
                bill.getSettledAt() != null, pending, parts);
    }
}
