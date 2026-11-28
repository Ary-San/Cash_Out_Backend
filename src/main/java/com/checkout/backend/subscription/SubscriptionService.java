package com.checkout.backend.subscription;

import com.anthropic.client.AnthropicClient;
import com.checkout.backend.ai.AiQuota;
import com.checkout.backend.ai.AiUnavailableException;
import com.checkout.backend.ai.Claude;
import com.checkout.backend.assistant.detected.gmail.GmailClient;
import com.checkout.backend.assistant.detected.gmail.GmailService;
import com.checkout.backend.exceptions.InvalidRequestException;
import com.checkout.backend.exceptions.ResourceNotFoundException;
import com.checkout.backend.exceptions.TooManyRequestsException;
import com.checkout.backend.notification.center.Notification;
import com.checkout.backend.notification.center.NotificationService;
import com.checkout.backend.subscription.Subscription.Billing;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.Subscription.Engine;
import com.checkout.backend.subscription.Subscription.Kind;
import com.checkout.backend.subscription.Subscription.Lifecycle;
import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.Subscription.Source;
import com.checkout.backend.subscription.Subscription.Status;
import com.checkout.backend.subscription.SubscriptionRules.Event;
import com.checkout.backend.subscription.SubscriptionRules.EventType;
import com.checkout.backend.subscription.SubscriptionRules.Summary;
import com.checkout.backend.subscription.engine.MailText;
import com.checkout.backend.subscription.engine.SieReports;
import com.checkout.backend.subscription.engine.SubscriptionDecision;
import com.checkout.backend.subscription.engine.SubscriptionEngine;
import com.checkout.backend.subscription.engine.SubscriptionFeedback;
import com.checkout.backend.subscription.engine.SubscriptionFeedbackRepository;
import com.checkout.backend.user.model.User;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Las suscripciones: de los correos (solo a pedido) y de cobros repetidos en los
 * movimientos. Claude lee; las reglas deciden; se guarda solo el servicio, el monto
 * y las fechas. Avisa 3 dias antes de cada cobro esperado.
 */
@Service
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);
    static final Set<Integer> MONTHS = Set.of(3, 6, 12);
    private static final int MAX_MAILS = 200;

    /** Remitentes conocidos y asuntos de cobros: lo que se busca en Gmail. */
    static final String QUERY = "(from:(netflix.com OR spotify.com OR disneyplus.com OR max.com OR hbomax.com OR primevideo.com "
            + "OR amazon.com OR youtube.com OR google.com OR apple.com OR microsoft.com OR adobe.com OR canva.com OR openai.com "
            + "OR anthropic.com OR crunchyroll.com OR claro.com.pe OR movistar.com.pe OR entel.pe OR smartfit.com.pe OR duolingo.com) "
            + "OR subject:(recibo OR factura OR \"tu suscripción\" OR renovación OR receipt OR \"your subscription\" OR \"payment failed\" "
            + "OR cancelad OR \"se canceló\" OR membresía OR \"pago recurrente\"))";

    private final SubscriptionRepository subscriptions;
    private final SubscriptionReader reader;
    private final GmailService gmail;
    private final NotificationService notifications;
    private final Claude claude;
    private final AiQuota quota;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SubscriptionEngine engine;
    private final SieReports reports;
    private final SubscriptionFeedbackRepository feedback;
    private final SubscriptionEngine.Mode mode;
    private final java.util.concurrent.Executor executor;
    private final boolean background;

    private void background(Runnable task) {
        executor.execute(task);
    }

    public SubscriptionService(SubscriptionRepository subscriptions, SubscriptionReader reader, GmailService gmail,
                               NotificationService notifications, Claude claude, AiQuota quota, JdbcTemplate jdbc, Clock clock,
                               SubscriptionEngine engine, SieReports reports, SubscriptionFeedbackRepository feedback,
                               @Value("${subscriptions.engine:sie}") String mode,
                               @org.springframework.beans.factory.annotation.Qualifier("mailExecutor") java.util.concurrent.Executor executor,
                               @Value("${gmail.background:true}") boolean background) {
        this.executor = executor;
        this.background = background;
        this.subscriptions = subscriptions;
        this.reader = reader;
        this.gmail = gmail;
        this.notifications = notifications;
        this.claude = claude;
        this.quota = quota;
        this.jdbc = jdbc;
        this.clock = clock;
        this.engine = engine;
        this.reports = reports;
        this.feedback = feedback;
        this.mode = SubscriptionEngine.Mode.valueOf(mode.strip().toUpperCase(java.util.Locale.ROOT));
    }

    public SubscriptionEngine.Mode mode() {
        return mode;
    }

    /**
     * @param lastEvent      el ultimo correo o movimiento (CHARGE, RENEWAL_NOTICE, TRIAL_END, PAYMENT_FAILED, CANCELLED)
     * @param kind           suscripcion o pago fijo de un servicio
     * @param lifecycle      el estado de la relacion (motor nuevo); null en lo del sistema anterior
     * @param billing        el estado del cobro (motor nuevo)
     * @param requiresReview no se da por segura: la persona tiene que confirmarla
     * @param proofs         las pruebas, para mostrar por que se detecto
     */
    public record SubscriptionView(Long id, String service, BigDecimal amount, String currency, Period period, LocalDate lastChargeDate,
                                   LocalDate nextExpectedDate, Status status, Source source, int evidence, String lastEvent,
                                   LocalDate lastEventDate, String product, Kind kind, Lifecycle lifecycle, Billing billing,
                                   Integer confidence, Confidence confidenceLevel, boolean requiresReview, boolean userConfirmed,
                                   LocalDate accessUntil, LocalDate trialEnds, Engine engine, List<SubscriptionEngine.EvidenceView> proofs) {
    }

    /**
     * @param monthlyPen      lo que se va al mes en soles (anuales /12, semanales x52/12), de las activas y confirmadas
     * @param monthlyUsd      lo mismo de las cobradas en dolares
     * @param billsMonthlyPen los pagos fijos de servicios (luz, internet), aparte
     */
    public record ListView(List<SubscriptionView> subscriptions, BigDecimal monthlyPen, BigDecimal yearlyPen, BigDecimal monthlyUsd,
                           BigDecimal billsMonthlyPen, String engine) {
    }

    /** @param engine que motor decidio (LEGACY, SHADOW o SIE) */
    public record ScanResult(int mailsRead, int found, String engine) {
    }

    /** La lista, despues de mirar los movimientos (sin IA ni Gmail: es barato). */
    @Transactional
    public ListView list(User user) {
        if (mode == SubscriptionEngine.Mode.SIE) {
            // El motor nuevo decide de nuevo con lo ya leido y los movimientos: sin Claude ni Gmail.
            engine.apply(user.getId(), engine.decideAll(user.getId(), LocalDate.now(clock)));
        } else {
            detectFromMovements(user);
            refreshFromMovements(user);
        }
        List<Subscription> all = subscriptions.findByUserIdOrderByServiceAsc(user.getId()).stream().filter(s -> !s.isDismissed()).toList();
        BigDecimal pen = BigDecimal.ZERO;
        BigDecimal usd = BigDecimal.ZERO;
        BigDecimal bills = BigDecimal.ZERO;
        for (Subscription s : all) {
            // Solo lo confirmado suma: lo "probable" o por revisar todavia no es un gasto seguro.
            if (s.getStatus() != Status.ACTIVE || s.getAmount() == null || s.isRequiresReview()) continue;
            BigDecimal monthly = monthly(s.getAmount(), s.getPeriod());
            if (s.getKind() == Kind.RECURRING_BILL) {
                if (!"USD".equals(s.getCurrency())) bills = bills.add(monthly);
            } else if ("USD".equals(s.getCurrency())) usd = usd.add(monthly);
            else pen = pen.add(monthly);
        }
        List<SubscriptionView> views = all.stream().sorted((a, b) -> Integer.compare(a.getStatus().ordinal(), b.getStatus().ordinal()))
                .map(this::view).toList();
        pen = pen.setScale(2, RoundingMode.HALF_UP);
        return new ListView(views, pen, pen.multiply(BigDecimal.valueOf(12)), usd.setScale(2, RoundingMode.HALF_UP),
                bills.setScale(2, RoundingMode.HALF_UP), mode.name());
    }

    /** Que haria (o hizo) el motor nuevo frente al anterior, en la ultima busqueda. */
    @Transactional(readOnly = true)
    public SieReports.Comparison compare(User user) {
        return reports.compare(user.getId(), mode);
    }

    /** "Buscar mis suscripciones" en los correos de los ultimos 3, 6 o 12 meses. */
    public ScanResult scanEmail(User user, int months) {
        if (!MONTHS.contains(months)) {
            throw new InvalidRequestException("Elige 3, 6 o 12 meses.");
        }
        AnthropicClient client = claude.client()
                .orElseThrow(() -> new AiUnavailableException("La búsqueda en tus correos no está disponible ahora."));
        if (!quota.tryUse(user.getId(), AiQuota.Use.SUBSCRIPTIONS)) {
            throw new TooManyRequestsException("Ya buscaste suscripciones hoy. Mañana puedes buscar de nuevo.");
        }
        LocalDate today = LocalDate.now(clock);
        long since = today.minusMonths(months).atStartOfDay(ZoneId.of("America/Lima")).toEpochSecond();
        // Los servicios y, ademas, los avisos de consumo del banco ("Consumo en SPOTIFY"): son la prueba del cobro.
        List<String> banks = gmail.bankSenders();
        String query = banks.isEmpty() ? QUERY : "(" + QUERY + " OR from:(" + String.join(" OR ", banks) + "))";
        List<GmailClient.Message> mails;
        try {
            mails = gmail.searchFull(user, query + " after:" + since, MAX_MAILS);
        } catch (RuntimeException e) {
            // Claude no llego a leer nada: la busqueda del dia no se pierde.
            quota.refund(user.getId(), AiQuota.Use.SUBSCRIPTIONS);
            throw e;
        }
        if (mode == SubscriptionEngine.Mode.SIE) {
            SubscriptionEngine.Run run = engine.analyze(user.getId(), client, texts(mails), SubscriptionDecision.Mode.SIE);
            engine.apply(user.getId(), run.decisions());
            return new ScanResult(mails.size(), (int) run.decisions().stream().filter(d -> d.shown()).count(), mode.name());
        }
        List<Event> events = new java.util.ArrayList<>(reader.read(client, mails, today));
        // Lo anotado en los movimientos tambien es un cobro de ese servicio.
        events.addAll(chargesInMovements(user, events.stream().map(Event::service).toList(), today));
        List<Summary> found = SubscriptionRules.summarize(events, today);
        save(user, found, Source.EMAIL);
        if (mode == SubscriptionEngine.Mode.SHADOW) {
            // El motor nuevo lee los mismos correos y solo registra lo que haria: no toca las suscripciones.
            // Va en segundo plano para no alargar la respuesta (la web espera 2 minutos como mucho).
            List<MailText> texts = texts(mails);
            Runnable shadow = () -> {
                try {
                    engine.analyze(user.getId(), client, texts, SubscriptionDecision.Mode.SHADOW);
                } catch (RuntimeException e) {
                    log.warn("El motor nuevo (sombra) fallo: {}", e.getClass().getSimpleName());
                }
            };
            if (background) background(shadow);
            else shadow.run();
        }
        return new ScanResult(mails.size(), found.size(), mode.name());
    }

    private static List<MailText> texts(List<GmailClient.Message> mails) {
        return mails.stream().map(m -> new MailText(m.id(), m.from(), m.subject(), m.receivedAt().atZone(ZoneId.of("America/Lima")).toLocalDate(),
                m.text())).toList();
    }

    @Transactional
    public SubscriptionView markCancelled(User user, Long id) {
        Subscription s = owned(user, id);
        s.setStatus(Status.CANCELLED);
        s.setNextExpectedDate(null);
        s.setUserCancelledAt(LocalDateTime.now(clock));
        s.setUpdatedAt(LocalDateTime.now(clock));
        return view(s);
    }

    /** "No es suscripcion" (el boton de antes): se guarda como "es una compra unica". */
    @Transactional
    public void dismiss(User user, Long id) {
        feedback(user, id, SubscriptionFeedback.Verdict.ONE_TIME);
    }

    /**
     * La correccion de la persona. Se guarda con lo que el motor habia dicho y sus
     * pruebas, y cambia solo su cuenta: "compra unica" la esconde y no se vuelve a
     * sugerir; "es una suscripcion" la deja confirmada; "no estoy seguro" la deja por revisar.
     *
     * @return la suscripcion como queda, o null si se escondio
     */
    @Transactional
    public SubscriptionView feedback(User user, Long id, SubscriptionFeedback.Verdict verdict) {
        Subscription s = owned(user, id);
        SubscriptionFeedback f = new SubscriptionFeedback();
        f.setUserId(user.getId());
        f.setSubscriptionId(s.getId());
        f.setEntityKey(s.getServiceKey());
        f.setMerchant(s.getService());
        f.setPreviousLabel(s.getEngine() == Engine.SIE
                ? "SIE " + s.getConfidenceLevel() + " " + s.getConfidence() + " " + s.getKind() + (s.isRequiresReview() ? " REVIEW" : "")
                : "LEGACY " + s.getStatus());
        f.setVerdict(verdict);
        f.setEvidence(s.getEvidence());
        f.setMessageIds(String.join(",", engine.evidenceOf(s).stream().map(SubscriptionEngine.EvidenceView::messageId)
                .filter(java.util.Objects::nonNull).distinct().limit(30).toList()));
        f.setCreatedAt(LocalDateTime.now(clock));
        feedback.save(f);
        switch (verdict) {
            case IS_SUBSCRIPTION -> {
                s.setUserConfirmed(true);
                s.setRequiresReview(false);
                s.setDismissed(false);
            }
            case ONE_TIME -> s.setDismissed(true);
            case NOT_SURE -> s.setRequiresReview(true);
        }
        s.setUpdatedAt(LocalDateTime.now(clock));
        return s.isDismissed() ? null : view(s);
    }

    /** Para el asistente: las activas y las que conviene revisar. */
    @Transactional
    public ListView forAssistant(User user) {
        // Sin las citas de los correos: al asistente le basta el servicio, el monto y los estados.
        ListView all = list(user);
        List<SubscriptionView> plain = all.subscriptions().stream().map(v -> new SubscriptionView(v.id(), v.service(), v.amount(), v.currency(),
                v.period(), v.lastChargeDate(), v.nextExpectedDate(), v.status(), v.source(), v.evidence(), v.lastEvent(), v.lastEventDate(),
                v.product(), v.kind(), v.lifecycle(), v.billing(), v.confidence(), v.confidenceLevel(), v.requiresReview(), v.userConfirmed(),
                v.accessUntil(), v.trialEnds(), v.engine(), List.of())).toList();
        return new ListView(plain, all.monthlyPen(), all.yearlyPen(), all.monthlyUsd(), all.billsMonthlyPen(), all.engine());
    }

    /** Cada dia a las 9: aviso de los cobros esperados en 3 dias. */
    @Scheduled(cron = "${subscriptions.remind-cron:0 0 9 * * *}", zone = "America/Lima")
    @Transactional
    public void remindUpcoming() {
        LocalDate in3 = LocalDate.now(clock).plusDays(3);
        for (Subscription s : subscriptions.findByStatusAndNextExpectedDateAndDismissedFalse(Status.ACTIVE, in3)) {
            // Lo "probable" no se avisa: todavia no se sabe si es una suscripcion.
            if (in3.equals(s.getRemindedFor()) || s.isRequiresReview()) continue;
            s.setRemindedFor(in3);
            String amount = s.getAmount() == null ? "" : ": " + ("USD".equals(s.getCurrency()) ? "US$ " : "S/ ")
                    + s.getAmount().setScale(2, RoundingMode.HALF_UP);
            try {
                notifications.notify(s.getUserId(), Notification.Type.GENERAL, s.getService() + " te cobra en 3 días",
                        "Cobro esperado el " + in3 + amount + ". Si ya no la usas, es buen momento para cancelarla.", "/suscripciones",
                        "subscription:" + s.getId() + ":" + in3);
            } catch (RuntimeException e) {
                log.warn("No se pudo avisar la suscripcion {}: {}", s.getId(), e.getMessage());
            }
        }
    }

    // ----------------------------------------------------------------

    /**
     * Los gastos anotados cuya descripcion nombra a un servicio ya encontrado ("Spotify
     * Premium", "Pago NETFLIX"): cuentan como cobros de ese servicio.
     */
    List<Event> chargesInMovements(User user, List<String> services, LocalDate today) {
        List<String> keys = services.stream().map(SubscriptionRules::key).filter(k -> k.length() >= 4).distinct().toList();
        if (keys.isEmpty()) return List.of();
        List<Event> charges = new java.util.ArrayList<>();
        jdbc.query("SELECT description, amount, date FROM expenses WHERE user_id = ? AND date >= ? AND description IS NOT NULL",
                rs -> {
                    String description = SubscriptionRules.key(rs.getString("description"));
                    for (String key : keys) {
                        if ((" " + description + " ").contains(" " + key + " ")) {
                            charges.add(new Event(key, null, rs.getBigDecimal("amount"), "PEN", Period.UNKNOWN, EventType.CHARGE,
                                    rs.getDate("date").toLocalDate()));
                            break;
                        }
                    }
                }, user.getId(), today.minusMonths(13));
        return charges;
    }

    /** Cobros repetidos en los gastos de los ultimos 13 meses. */
    void detectFromMovements(User user) {
        LocalDate today = LocalDate.now(clock);
        List<Event> expenses = jdbc.query("SELECT description, amount, date FROM expenses WHERE user_id = ? AND date >= ? AND description IS NOT NULL",
                (rs, i) -> new Event(rs.getString("description"), null, rs.getBigDecimal("amount"), "PEN", Period.UNKNOWN, EventType.CHARGE,
                        rs.getDate("date").toLocalDate()), user.getId(), today.minusMonths(13));
        // Tambien lo que llego por avisos y sigue en la bandeja (sin confirmar): sin repetir lo ya confirmado.
        java.util.Set<String> seen = new java.util.HashSet<>();
        expenses.forEach(e -> seen.add(e.date() + "|" + e.amount().stripTrailingZeros().toPlainString()));
        List<Event> all = new java.util.ArrayList<>(expenses);
        jdbc.query("SELECT description, amount, occurred_at FROM detected_movements WHERE user_id = ? AND kind = 'EXPENSE' "
                        + "AND status = 'PENDING' AND description IS NOT NULL AND amount IS NOT NULL AND occurred_at >= ?",
                rs -> {
                    LocalDate date = rs.getTimestamp("occurred_at").toLocalDateTime().toLocalDate();
                    BigDecimal amount = rs.getBigDecimal("amount");
                    if (seen.add(date + "|" + amount.stripTrailingZeros().toPlainString())) {
                        all.add(new Event(rs.getString("description"), null, amount, "PEN", Period.UNKNOWN, EventType.CHARGE, date));
                    }
                }, user.getId(), today.minusMonths(13).atStartOfDay());
        List<Summary> found = SubscriptionRules.summarize(SubscriptionRules.fromMovements(all), today);
        save(user, found, Source.MOVEMENTS);
    }

    /**
     * Las suscripciones que salieron de los correos se ponen al dia con los gastos
     * anotados despues: un cobro nuevo de "Spotify" la deja activa con su proximo cobro.
     */
    void refreshFromMovements(User user) {
        LocalDate today = LocalDate.now(clock);
        List<Subscription> fromMail = subscriptions.findByUserIdOrderByServiceAsc(user.getId()).stream()
                .filter(s -> s.getSource() == Source.EMAIL && !s.isDismissed()).toList();
        if (fromMail.isEmpty()) return;
        List<Event> charges = chargesInMovements(user, fromMail.stream().map(Subscription::getServiceKey).toList(), today);
        for (Subscription s : fromMail) {
            charges.stream().filter(c -> c.service().equals(s.getServiceKey())).map(Event::date).max(LocalDate::compareTo).ifPresent(last -> {
                if (s.getLastChargeDate() != null && !last.isAfter(s.getLastChargeDate())) return;
                if (s.getUserCancelledAt() != null && !last.isAfter(s.getUserCancelledAt().toLocalDate())) return;
                s.setLastChargeDate(last);
                s.setUserCancelledAt(null);
                boolean active = java.time.temporal.ChronoUnit.DAYS.between(last, today) <= SubscriptionRules.window(s.getPeriod());
                s.setStatus(active ? Status.ACTIVE : Status.MAYBE_EXPIRED);
                s.setNextExpectedDate(active ? SubscriptionRules.nextAfter(last, s.getPeriod(), today) : null);
                if (s.getLastEventDate() == null || last.isAfter(s.getLastEventDate())) {
                    s.setLastEvent(EventType.CHARGE.name());
                    s.setLastEventDate(last);
                }
                s.setUpdatedAt(LocalDateTime.now(clock));
            });
        }
    }

    /** Guarda lo encontrado sin pisar lo que la persona decidio (escondida, "ya la cancele"). */
    @Transactional
    void save(User user, List<Summary> found, Source source) {
        LocalDateTime now = LocalDateTime.now(clock);
        for (Summary f : found) {
            Subscription s = subscriptions.findByUserIdAndServiceKey(user.getId(), f.key()).orElse(null);
            if (s != null && s.getSource() == Source.EMAIL && source == Source.MOVEMENTS) {
                continue; // Lo que se leyo de los correos es mas completo que lo de los movimientos.
            }
            if (s == null) {
                s = new Subscription();
                s.setUserId(user.getId());
                s.setServiceKey(f.key());
            }
            s.setService(f.service().length() > 80 ? f.service().substring(0, 80) : f.service());
            s.setSenderDomain(f.domain());
            s.setAmount(f.amount());
            s.setCurrency(f.currency());
            s.setPeriod(f.period());
            s.setLastChargeDate(f.lastCharge());
            s.setEvidenceCount(f.evidence());
            s.setLastEvent(f.lastEvent() == null ? null : f.lastEvent().name());
            s.setLastEventDate(f.lastEventDate());
            s.setSource(source);
            boolean cancelledByUser = s.getUserCancelledAt() != null
                    && (f.lastCharge() == null || !f.lastCharge().isAfter(s.getUserCancelledAt().toLocalDate()));
            s.setStatus(cancelledByUser ? Status.CANCELLED : f.status());
            s.setNextExpectedDate(cancelledByUser ? null : f.nextExpected());
            if (!cancelledByUser) s.setUserCancelledAt(null);
            s.setUpdatedAt(now);
            subscriptions.save(s);
        }
    }

    static BigDecimal monthly(BigDecimal amount, Period period) {
        return switch (period) {
            case YEARLY -> amount.divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
            case SEMIANNUAL -> amount.divide(BigDecimal.valueOf(6), 2, RoundingMode.HALF_UP);
            case QUARTERLY -> amount.divide(BigDecimal.valueOf(3), 2, RoundingMode.HALF_UP);
            case WEEKLY -> amount.multiply(BigDecimal.valueOf(52)).divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP);
            default -> amount;
        };
    }

    private Subscription owned(User user, Long id) {
        return subscriptions.findByIdAndUserId(id, user.getId()).orElseThrow(() -> new ResourceNotFoundException("Suscripción", id));
    }

    private SubscriptionView view(Subscription s) {
        return new SubscriptionView(s.getId(), s.getService(), s.getAmount(), s.getCurrency(), s.getPeriod(), s.getLastChargeDate(),
                s.getNextExpectedDate(), s.getStatus(), s.getSource(), s.getEvidenceCount(), s.getLastEvent(), s.getLastEventDate(),
                s.getProduct(), s.getKind(), s.getLifecycle(), s.getBilling(), s.getConfidence(), s.getConfidenceLevel(), s.isRequiresReview(),
                s.isUserConfirmed(), s.getAccessUntil(), s.getTrialEnds(), s.getEngine(), engine.evidenceOf(s));
    }
}
