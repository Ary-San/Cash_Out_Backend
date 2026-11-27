package com.checkout.backend.whatsapp;

import com.checkout.backend.ai.assistant.ChatDtos.ChatRequest;
import com.checkout.backend.ai.assistant.ChatDtos.ChatResponse;
import com.checkout.backend.ai.assistant.ChatDtos.Turn;
import com.checkout.backend.ai.assistant.FinanceAssistantService;
import com.checkout.backend.assistant.classifier.Classification.Kind;
import com.checkout.backend.assistant.dto.ConfirmDraftRequest;
import com.checkout.backend.assistant.dto.ConfirmDraftResponse;
import com.checkout.backend.assistant.dto.Draft;
import com.checkout.backend.assistant.dto.DraftRequest;
import com.checkout.backend.assistant.service.AssistantService;
import com.checkout.backend.assistant.service.DraftConfirmationService;
import com.checkout.backend.exceptions.ApiException;
import com.checkout.backend.savings.expense.model.ExpenseCategory;
import com.checkout.backend.security.RateLimiter;
import com.checkout.backend.savings.expense.service.ExpenseService;
import com.checkout.backend.savings.income.service.IncomeService;
import com.checkout.backend.savings.service.SavingsService;
import com.checkout.backend.token_wallet.service.TokenWalletService;
import com.checkout.backend.user.model.Role;
import com.checkout.backend.user.model.User;
import com.checkout.backend.user.model.UserStatus;
import com.checkout.backend.user.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Registrar movimientos escribiendo por WhatsApp.
 *
 * El mensaje pasa por el mismo camino que una frase en la app (Claude Haiku o
 * el parser de reglas, y las reglas del usuario), y se anota directo: la
 * respuesta dice que se guardo y ofrece DESHACER. No depende de Twilio: el
 * controller traduce su formato, asi cambiar de proveedor no toca esto.
 *
 * Ni los mensajes ni los numeros completos van al log.
 */
@Service
public class WhatsAppService {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppService.class);

    static final Duration CODE_LIFETIME = Duration.ofMinutes(15);
    static final Duration UNDO_WINDOW = Duration.ofHours(1);
    /** Codigos que puede probar un numero antes de tener que esperar. */
    static final int MAX_CODE_ATTEMPTS = 5;
    static final Duration CODE_ATTEMPTS_WINDOW = Duration.ofMinutes(15);
    private static final int MAX_TEXT = 500;
    private static final int MAX_REPLY = 1500;
    private static final Pattern CODE = Pattern.compile("\\bCO-?(\\d{6})\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PHONE = Pattern.compile("\\+\\d{8,15}");
    private static final Map<ExpenseCategory, String> CATEGORY = Map.of(
            ExpenseCategory.FOOD, "Comida", ExpenseCategory.TRANSPORT, "Transporte", ExpenseCategory.SERVICES, "Servicios",
            ExpenseCategory.EDUCATION, "Educación", ExpenseCategory.LEISURE, "Ocio", ExpenseCategory.HEALTH, "Salud",
            ExpenseCategory.OTHER, "Otros");

    static final String HELP = """
            Escríbeme tus gastos e ingresos como hablas, y los anoto en Cash-Out:
            • almuerzo 15
            • ayer taxi 12 y chifa 35 con yape
            • me pagaron 800 del cachuelo

            Otros comandos:
            • SALDO: cuánto tienes disponible y tus fichas
            • DESHACER: borra lo último que anoté (hasta 1 hora después)
            • Pregúntame lo que quieras terminando con "?" (ej. ¿en qué gasté más este mes?)""";

    private final WhatsAppLinkRepository links;
    private final UserRepository users;
    private final AssistantService drafts;
    private final DraftConfirmationService confirmations;
    private final ExpenseService expenses;
    private final IncomeService incomes;
    private final SavingsService savings;
    private final TokenWalletService wallet;
    private final FinanceAssistantService assistant;
    private final RateLimiter rateLimiter;
    private final Clock clock;
    private final String number;
    private final String sandboxJoin;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();

    public WhatsAppService(WhatsAppLinkRepository links, UserRepository users, AssistantService drafts,
                           DraftConfirmationService confirmations, ExpenseService expenses, IncomeService incomes,
                           SavingsService savings, TokenWalletService wallet, FinanceAssistantService assistant,
                           RateLimiter rateLimiter, Clock clock, TransactionTemplate transaction,
                           @Value("${app.whatsapp.number:+14155238886}") String number,
                           @Value("${app.whatsapp.sandbox-join:}") String sandboxJoin) {
        this.rateLimiter = rateLimiter;
        this.links = links;
        this.users = users;
        this.drafts = drafts;
        this.confirmations = confirmations;
        this.expenses = expenses;
        this.incomes = incomes;
        this.savings = savings;
        this.wallet = wallet;
        this.assistant = assistant;
        this.clock = clock;
        this.transaction = transaction;
        this.number = number;
        this.sandboxJoin = sandboxJoin;
    }

    /**
     * El estado para la pantalla de Perfil.
     *
     * @param phone     enmascarado ("+51 9•• ••• 777"); null si no hay numero vinculado
     * @param code      el codigo vigente para vincular; null si no hay uno
     * @param number    el numero de Cash-Out al que se escribe
     * @param joinText  lo que hay que mandar primero al sandbox de Twilio; null si no aplica
     */
    public record Status(boolean linked, String phone, String code, LocalDateTime codeExpiresAt, String number,
                         String joinText) {
    }

    @Transactional(readOnly = true)
    public Status status(User user) {
        return links.findByUserId(user.getId()).map(this::statusOf).orElseGet(() -> statusOf(null));
    }

    /** Un codigo nuevo para vincular (o cambiar) el numero; el anterior deja de servir. */
    @Transactional
    public Status newCode(User user) {
        WhatsAppLink link = links.findByUserId(user.getId()).orElseGet(() -> {
            WhatsAppLink created = new WhatsAppLink();
            created.setUserId(user.getId());
            return created;
        });
        String code;
        do {
            code = "CO-" + String.format("%06d", random.nextInt(1_000_000));
        } while (links.findByLinkCode(code).isPresent());
        link.setLinkCode(code);
        link.setCodeExpiresAt(LocalDateTime.now(clock).plus(CODE_LIFETIME));
        return statusOf(links.save(link));
    }

    @Transactional
    public void unlink(User user) {
        links.deleteByUserId(user.getId());
    }

    /**
     * Atiende un mensaje que llego por WhatsApp y devuelve la respuesta.
     *
     * Sin transaccion propia: cada movimiento se guarda en la suya, asi uno sin
     * saldo no deshace los otros, y la llamada a Claude no retiene la base.
     *
     * @param phone el remitente en E.164, ya validado por quien llama
     */
    public String handle(String phone, String message) {
        String text = message == null ? "" : message.strip();
        if (!PHONE.matcher(phone).matches()) {
            return "No pude leer tu número.";
        }

        Matcher code = CODE.matcher(text);
        if (code.find()) {
            // Un codigo son seis digitos y vale quince minutos: probandolos desde un
            // numero cualquiera, sin techo, acertar es cuestion de insistir.
            if (!rateLimiter.tryAcquire("whatsapp-code:" + phone, MAX_CODE_ATTEMPTS, CODE_ATTEMPTS_WINDOW)) {
                return "Probaste varios códigos seguidos. Espera unos minutos y pide uno nuevo en la app "
                        + "(Perfil > WhatsApp).";
            }
            return link(phone, "CO-" + code.group(1));
        }

        Optional<WhatsAppLink> link = links.findByPhone(phone);
        if (link.isEmpty()) {
            return "Hola 👋 Este número todavía no está vinculado a Cash-Out. En la app entra a Perfil > WhatsApp, "
                    + "toca \"Vincular\" y mándame el código que te muestra.";
        }
        Optional<User> found = users.findById(link.get().getUserId());
        // El numero sigue vinculado despues de bloquear o dar de baja una cuenta, asi
        // que el estado se comprueba aqui: por este camino no hay sesion que revisar.
        if (found.isEmpty() || found.get().getRoles().contains(Role.GUEST)
                || found.get().getStatus() != UserStatus.ACTIVE) {
            return "Esta cuenta no puede registrar movimientos.";
        }
        User user = found.get();

        String command = plain(text);
        if (command.isEmpty() || command.equals("ayuda") || command.equals("hola") || command.equals("menu")) {
            return HELP;
        }
        if (command.equals("saldo")) {
            return balance(user);
        }
        if (command.equals("deshacer")) {
            return undo(link.get().getId(), user);
        }
        if (text.endsWith("?") || text.startsWith("¿")) {
            return ask(user, text);
        }
        return record(link.get().getId(), user, text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text);
    }

    /** Todo o nada: soltar el numero de otra cuenta y ponerlo en esta van juntos. */
    String link(String phone, String code) {
        return transaction.execute(status -> linkInTransaction(phone, code));
    }

    private String linkInTransaction(String phone, String code) {
        Optional<WhatsAppLink> pending = links.findByLinkCode(code);
        if (pending.isEmpty() || pending.get().getCodeExpiresAt() == null
                || pending.get().getCodeExpiresAt().isBefore(LocalDateTime.now(clock))) {
            return "Ese código no es válido o ya venció. Pide uno nuevo en la app (Perfil > WhatsApp).";
        }
        // Un numero es de una sola cuenta: si estaba en otra, se suelta de ahi.
        links.findByPhone(phone).filter(other -> !other.getId().equals(pending.get().getId())).ifPresent(other -> {
            other.setPhone(null);
            links.saveAndFlush(other);
        });
        WhatsAppLink link = pending.get();
        link.setPhone(phone);
        link.setLinkCode(null);
        link.setCodeExpiresAt(null);
        link.setLinkedAt(LocalDateTime.now(clock));
        links.save(link);
        String name = users.findById(link.getUserId()).map(User::getName).map(n -> n.split("\\s+")[0]).orElse("");
        return "¡Listo" + (name.isEmpty() ? "" : ", " + name) + "! Tu WhatsApp quedó vinculado a Cash-Out.\n\n" + HELP;
    }

    private String record(long linkId, User user, String text) {
        List<Draft> read;
        try {
            read = drafts.drafts(user, new DraftRequest(text, null)).drafts();
        } catch (ApiException e) {
            return "No entendí ese mensaje. " + e.getMessage();
        }
        List<String> saved = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        List<String> batch = new ArrayList<>();
        BigDecimal tokens = BigDecimal.ZERO;

        for (Draft draft : read) {
            BigDecimal amount = draft.amountPen() != null ? draft.amountPen() : draft.amount();
            String what = draft.description() == null ? "Movimiento" : draft.description();
            if (amount == null || amount.signum() <= 0 || ("USD".equals(draft.currency()) && draft.amountPen() == null)) {
                problems.add(what + ": no entendí el monto.");
                continue;
            }
            Kind kind = Kind.valueOf(draft.kind());
            ExpenseCategory category = draft.category() == null ? ExpenseCategory.OTHER : ExpenseCategory.valueOf(draft.category());
            boolean usd = "USD".equals(draft.currency());
            try {
                ConfirmDraftResponse created = confirmations.confirm(user, new ConfirmDraftRequest(kind, amount,
                        draft.date(), draft.description(), kind == Kind.EXPENSE ? category : null, null, null, false,
                        usd ? "USD" : null, usd ? draft.amount() : null));
                batch.add((kind == Kind.EXPENSE ? "E" : "I") + created.id());
                if (created.tokensEarned() != null) {
                    tokens = tokens.add(created.tokensEarned());
                }
                saved.add("• " + what + ": " + soles(amount) + (kind == Kind.EXPENSE ? " (" + CATEGORY.get(category) + ")"
                        : " (ingreso)"));
            } catch (ApiException | ResponseStatusException e) {
                problems.add(what + ": " + e.getMessage());
            }
        }

        if (saved.isEmpty() && problems.isEmpty()) {
            return "No encontré ningún gasto ni ingreso en tu mensaje. Escribe AYUDA para ver ejemplos.";
        }
        if (!batch.isEmpty()) {
            remember(linkId, String.join(",", batch));
        }
        StringBuilder reply = new StringBuilder();
        if (!saved.isEmpty()) {
            reply.append("Anoté:\n").append(String.join("\n", saved));
            if (tokens.signum() > 0) {
                reply.append("\n\n+").append(tokens.stripTrailingZeros().toPlainString()).append(" fichas 🎉");
            }
            reply.append("\n\nResponde DESHACER si algo no era así.");
        }
        if (!problems.isEmpty()) {
            reply.append(reply.isEmpty() ? "" : "\n\n").append("No pude anotar:\n").append(String.join("\n", problems));
        }
        return reply.toString();
    }

    private void remember(long linkId, String batch) {
        links.findById(linkId).ifPresent(link -> {
            link.setLastBatch(batch);
            link.setLastBatchAt(LocalDateTime.now(clock));
            links.save(link);
        });
    }

    private String undo(long linkId, User user) {
        WhatsAppLink link = links.findById(linkId).orElseThrow();
        if (link.getLastBatch() == null || link.getLastBatchAt() == null
                || link.getLastBatchAt().plus(UNDO_WINDOW).isBefore(LocalDateTime.now(clock))) {
            return "No hay nada reciente para deshacer. Puedes borrar movimientos desde la app.";
        }
        int removed = 0;
        for (String item : link.getLastBatch().split(",")) {
            long id = Long.parseLong(item.substring(1));
            try {
                if (item.startsWith("E")) {
                    expenses.delete(user, id);
                } else {
                    incomes.delete(user, id);
                }
                removed++;
            } catch (ApiException e) {
                // Ya lo borro desde la app, o no se puede: se sigue con el resto.
            }
        }
        remember(linkId, null);
        return removed == 0 ? "Eso ya no estaba." : "Listo, borré " + (removed == 1 ? "lo último que anoté." : "los " + removed
                + " movimientos que anoté.");
    }

    private String balance(User user) {
        var summary = savings.getSummary(user);
        BigDecimal tokens = wallet.getSummary(user).getTokenBalance();
        return "Tienes " + soles(summary.getAvailableBalance()) + " disponibles"
                + (summary.getCommittedAmount().signum() > 0 ? " (y " + soles(summary.getCommittedAmount()) + " en tus metas)" : "")
                + ".\nFichas: " + tokens.setScale(2, RoundingMode.DOWN).toPlainString() + ".";
    }

    private String ask(User user, String question) {
        try {
            ChatResponse answer = assistant.chat(user, new ChatRequest(List.of(new Turn("user", question))));
            String reply = answer.reply();
            if (answer.blocks().stream().anyMatch(block -> !"text".equals(block.get("kind")))) {
                reply += "\n\n(Abre Cash-Out para verlo con gráficos y detalle.)";
            }
            return reply.length() > MAX_REPLY ? reply.substring(0, MAX_REPLY) + "…" : reply;
        } catch (ResponseStatusException e) {
            return e.getReason() == null ? "El asistente no está disponible ahora." : e.getReason();
        } catch (RuntimeException e) {
            log.warn("El asistente no respondio por WhatsApp ({}).", e.getClass().getSimpleName());
            return "El asistente no pudo responder ahora. Intenta de nuevo en un rato.";
        }
    }

    private Status statusOf(WhatsAppLink link) {
        boolean codeValid = link != null && link.getLinkCode() != null && link.getCodeExpiresAt() != null
                && link.getCodeExpiresAt().isAfter(LocalDateTime.now(clock));
        return new Status(link != null && link.getPhone() != null, link == null ? null : mask(link.getPhone()),
                codeValid ? link.getLinkCode() : null, codeValid ? link.getCodeExpiresAt() : null, number,
                sandboxJoin == null || sandboxJoin.isBlank() ? null : "join " + sandboxJoin.strip());
    }

    /** "+51999888777" a "+51 9•• ••• 777": basta para reconocerlo, sin mostrarlo entero. */
    public static String mask(String phone) {
        if (phone == null || phone.length() < 8) {
            return null;
        }
        String country = phone.startsWith("+51") ? "+51" : phone.substring(0, phone.length() - 9);
        String rest = phone.substring(country.length());
        return country + " " + rest.charAt(0) + "•• ••• " + rest.substring(rest.length() - 3);
    }

    private static String soles(BigDecimal amount) {
        return "S/ " + String.format(Locale.US, "%,.2f", amount);
    }

    /** Sin tildes ni signos, en minusculas: "¡Deshacer!" es "deshacer". */
    private static String plain(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9 ]", "").strip();
    }

}
