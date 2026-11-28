package com.checkout.backend.subscription.engine;

import com.anthropic.client.AnthropicClient;
import com.checkout.backend.subscription.Subscription;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.Subscription.Engine;
import com.checkout.backend.subscription.Subscription.Lifecycle;
import com.checkout.backend.subscription.Subscription.Source;
import com.checkout.backend.subscription.Subscription.Status;
import com.checkout.backend.subscription.SubscriptionReader;
import com.checkout.backend.subscription.SubscriptionRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * El motor de suscripciones (SIE): lee los correos (con cache por correo), decide
 * con las pruebas de los ultimos 13 meses y, en modo SIE, guarda el resultado sin
 * pisar lo que la persona decidio. En modo sombra solo registra lo que haria.
 *
 * <p>El estado es una funcion de todas las lecturas guardadas mas los movimientos:
 * volver a buscar no duplica nada y un correo ya leido no se vuelve a pagar.
 */
@Service
public class SubscriptionEngine {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionEngine.class);
    private static final int HISTORY_MONTHS = 13;
    private static final int MAX_EVIDENCE_JSON = 3900;
    private static final int MAX_DETAIL = 1990;

    /** Que motor decide: el anterior, el nuevo en sombra (solo registra) o el nuevo. */
    public enum Mode { LEGACY, SHADOW, SIE }

    public record Run(String runId, int mailsSeen, int classified, int fromCache, int byRule, int unread, List<EntityDecision> decisions) {
    }

    private final SieClassifier classifier;
    private final SubscriptionEmailReadingRepository readings;
    private final SubscriptionDecisionRepository decisionsLog;
    private final SubscriptionRepository subscriptions;
    private final JdbcTemplate jdbc;
    private final SieDecider decider;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    public SubscriptionEngine(SieClassifier classifier, SubscriptionEmailReadingRepository readings, SubscriptionDecisionRepository decisionsLog,
                              SubscriptionRepository subscriptions, JdbcTemplate jdbc, SieProperties properties, Clock clock) {
        this.classifier = classifier;
        this.readings = readings;
        this.decisionsLog = decisionsLog;
        this.subscriptions = subscriptions;
        this.jdbc = jdbc;
        this.decider = new SieDecider(properties);
        this.clock = clock;
    }

    // ---------------------------------------------------------------- lectura

    /**
     * Lee los correos: los ya leidos salen de la cache, los descartables los decide el
     * filtro y solo el resto va a Claude. Todo queda guardado (sin el texto del correo).
     */
    @Transactional
    public Run analyze(Long userId, AnthropicClient client, List<MailText> mails, SubscriptionDecision.Mode mode) {
        String runId = UUID.randomUUID().toString();
        LocalDate today = LocalDate.now(clock);
        Map<String, MailText> unique = new LinkedHashMap<>();
        mails.forEach(m -> unique.putIfAbsent(m.id(), m));
        Set<String> cached = readings.findByUserIdAndMessageIdIn(userId, unique.keySet()).stream()
                .map(SubscriptionEmailReading::getMessageId).collect(Collectors.toSet());

        List<ClassifiedEmail> fresh = new ArrayList<>();
        List<MailText> toClaude = new ArrayList<>();
        Map<String, String> outcome = new LinkedHashMap<>();
        for (MailText mail : unique.values()) {
            if (cached.contains(mail.id())) {
                outcome.put(mail.id(), "CACHE");
                continue;
            }
            var byRule = EmailPreFilter.decide(mail, SubscriptionReader.domain(mail.from()));
            if (byRule.isPresent()) {
                fresh.add(byRule.get());
                outcome.put(mail.id(), "RULE");
            } else {
                toClaude.add(mail);
            }
        }
        int classifiedNow = 0;
        if (!toClaude.isEmpty() && client != null) {
            Map<String, SieReading.Item> items = classifier.classify(client, toClaude);
            for (MailText mail : toClaude) {
                SieReading.Item item = items.get(mail.id());
                if (item == null) {
                    // La tanda fallo: no se guarda nada y se vuelve a intentar en la proxima busqueda.
                    outcome.put(mail.id(), "UNREAD");
                    continue;
                }
                fresh.add(EvidenceVerifier.verify(item, mail, SubscriptionReader.domain(mail.from())));
                outcome.put(mail.id(), "CLAUDE");
                classifiedNow++;
            }
        } else {
            toClaude.forEach(m -> outcome.put(m.id(), "UNREAD"));
        }
        for (ClassifiedEmail e : fresh) save(userId, e);

        List<EntityDecision> decisions = decideAll(userId, today);
        log(userId, runId, mode, fresh, outcome, decisions);
        // Lo viejo se borra: las lecturas de mas de 13 meses y el registro de mas de 90 dias.
        readings.deleteOlderThan(userId, today.minusMonths(HISTORY_MONTHS + 1));
        decisionsLog.deleteOlderThan(userId, LocalDateTime.now(clock).minusDays(90));
        int fromCache = (int) outcome.values().stream().filter("CACHE"::equals).count();
        int byRule = (int) outcome.values().stream().filter("RULE"::equals).count();
        int unread = (int) outcome.values().stream().filter("UNREAD"::equals).count();
        return new Run(runId, unique.size(), classifiedNow, fromCache, byRule, unread, decisions);
    }

    private void save(Long userId, ClassifiedEmail email) {
        SubscriptionEmailReading r = new SubscriptionEmailReading();
        r.setUserId(userId);
        r.setMessageId(email.messageId());
        r.setMailDate(email.date());
        r.setReading(serialize(trimmed(email)));
        r.setReadAt(LocalDateTime.now(clock));
        readings.save(r);
    }

    /** Para que la lectura entre en la columna: pocas citas y cortas. */
    private static ClassifiedEmail trimmed(ClassifiedEmail e) {
        return new ClassifiedEmail(e.messageId(), e.date(), e.senderDomain(), e.classification(), e.merchant(), e.product(), e.processor(), e.amount(),
                e.currency(), e.frequency(), e.autoRenew(), e.nextBillingDate(), e.accessEnds(), e.trialEnds(),
                e.evidence().stream().limit(6).toList(), e.negative().stream().limit(4).toList(), e.review(), e.origin(), e.note());
    }

    private String serialize(ClassifiedEmail e) {
        String s = json.writeValueAsString(e);
        if (s.length() <= 4000) return s;
        // Si aun no entra, sin citas: la clase y los datos bastan para decidir de nuevo.
        return json.writeValueAsString(new ClassifiedEmail(e.messageId(), e.date(), e.senderDomain(), e.classification(), e.merchant(), e.product(),
                e.processor(), e.amount(), e.currency(), e.frequency(), e.autoRenew(), e.nextBillingDate(), e.accessEnds(), e.trialEnds(),
                List.of(), List.of(), true, e.origin(), "citas recortadas"));
    }

    // ---------------------------------------------------------------- decision

    /** Decide con todo lo guardado de los ultimos 13 meses mas los movimientos. Sin Claude ni Gmail. */
    @Transactional(readOnly = true)
    public List<EntityDecision> decideAll(Long userId, LocalDate today) {
        List<ClassifiedEmail> emails = new ArrayList<>();
        for (SubscriptionEmailReading r : readings.findByUserIdAndMailDateGreaterThanEqual(userId, today.minusMonths(HISTORY_MONTHS))) {
            try {
                emails.add(json.readValue(r.getReading(), ClassifiedEmail.class));
            } catch (RuntimeException e) {
                log.warn("Lectura de suscripcion ilegible ({}), se ignora.", r.getId());
            }
        }
        return decider.decide(emails, SieDecider.groupMovements(movements(userId, today)), today);
    }

    /** Gastos anotados y avisos aun sin confirmar de los ultimos 13 meses. */
    List<SieDecider.Movement> movements(Long userId, LocalDate today) {
        List<SieDecider.Movement> out = new ArrayList<>();
        jdbc.query("SELECT description, amount, date FROM expenses WHERE user_id = ? AND date >= ? AND description IS NOT NULL AND amount IS NOT NULL",
                rs -> {
                    out.add(new SieDecider.Movement(rs.getString("description"), rs.getBigDecimal("amount"), rs.getDate("date").toLocalDate()));
                }, userId, today.minusMonths(HISTORY_MONTHS));
        jdbc.query("SELECT description, amount, occurred_at FROM detected_movements WHERE user_id = ? AND kind = 'EXPENSE' AND status = 'PENDING' "
                        + "AND description IS NOT NULL AND amount IS NOT NULL AND occurred_at >= ?",
                rs -> {
                    out.add(new SieDecider.Movement(rs.getString("description"), rs.getBigDecimal("amount"),
                            rs.getTimestamp("occurred_at").toLocalDateTime().toLocalDate()));
                }, userId, today.minusMonths(HISTORY_MONTHS).atStartOfDay());
        return out;
    }

    // ---------------------------------------------------------------- registro

    private void log(Long userId, String runId, SubscriptionDecision.Mode mode, List<ClassifiedEmail> fresh, Map<String, String> outcome,
                     List<EntityDecision> decisions) {
        LocalDateTime now = LocalDateTime.now(clock);
        Map<String, ClassifiedEmail> byId = fresh.stream().collect(Collectors.toMap(ClassifiedEmail::messageId, e -> e, (a, b) -> a));
        List<SubscriptionDecision> rows = new ArrayList<>();
        outcome.forEach((messageId, how) -> {
            ClassifiedEmail e = byId.get(messageId);
            SubscriptionDecision d = base(userId, runId, mode, SubscriptionDecision.Scope.EMAIL, now);
            d.setMessageId(messageId.length() > 64 ? messageId.substring(0, 64) : messageId);
            d.setOutcome(how);
            if (e != null) {
                d.setClassification(e.classification().name());
                d.setService(cut(e.merchant(), 80));
                d.setDetail(cut(detail(e.note(), e.review(), e.evidence(), e.negative()), MAX_DETAIL));
            }
            rows.add(d);
        });
        for (EntityDecision e : decisions) {
            SubscriptionDecision d = base(userId, runId, mode, SubscriptionDecision.Scope.ENTITY, now);
            d.setEntityKey(cut(e.key(), 80));
            d.setService(cut(e.service(), 80));
            d.setScore(e.score());
            d.setConfidenceLevel(e.level().name());
            d.setClassification(e.kind().name());
            d.setOutcome(e.excluded() ? "EXCLUDED" : switch (e.level()) {
                case HIGH -> "CONFIRMED";
                case MEDIUM -> "PROBABLE";
                case LOW -> "INSUFFICIENT";
            });
            d.setDetail(cut(detail(e.reasoning(), e.review(), e.evidence(), e.negative()), MAX_DETAIL));
            rows.add(d);
        }
        decisionsLog.saveAll(rows);
    }

    private static SubscriptionDecision base(Long userId, String runId, SubscriptionDecision.Mode mode, SubscriptionDecision.Scope scope, LocalDateTime now) {
        SubscriptionDecision d = new SubscriptionDecision();
        d.setUserId(userId);
        d.setRunId(runId);
        d.setRunMode(mode);
        d.setDecisionScope(scope);
        d.setCreatedAt(now);
        return d;
    }

    public record EvidenceView(String type, String quote, LocalDate date, String source, String messageId) {
    }

    private record Detail(String why, boolean review, List<EvidenceView> evidence, List<EvidenceView> negative) {
    }

    private String detail(String why, boolean review, List<Evidence> evidence, List<Evidence> negative) {
        return json.writeValueAsString(new Detail(why, review, views(evidence, 6), views(negative, 4)));
    }

    static List<EvidenceView> views(List<Evidence> evidence, int max) {
        return evidence.stream().limit(max).map(e -> new EvidenceView(e.type().name(), e.quote(), e.date(), e.source(), e.messageId())).toList();
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---------------------------------------------------------------- aplicar (modo SIE)

    /**
     * Guarda lo que el motor confirma o ve probable. No pisa lo que la persona decidio:
     * lo escondido no vuelve, lo confirmado se queda, "ya la cancele" se respeta hasta un
     * cobro posterior. Lo del sistema anterior que el motor no confirma no se borra:
     * queda "por revisar".
     */
    @Transactional
    public void apply(Long userId, List<EntityDecision> decisions) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<Subscription> existing = subscriptions.findByUserIdOrderByServiceAsc(userId);
        Map<String, Subscription> byKey = new HashMap<>();
        existing.forEach(s -> byKey.put(s.getServiceKey(), s));
        Map<String, Long> shownPerMerchant = decisions.stream().filter(EntityDecision::shown)
                .collect(Collectors.groupingBy(d -> merchantKey(d.key()), Collectors.counting()));
        Set<Long> covered = new LinkedHashSet<>();

        for (EntityDecision d : decisions) {
            Subscription s = byKey.get(d.key());
            if (s == null && d.shown() && shownPerMerchant.getOrDefault(merchantKey(d.key()), 0L) == 1) {
                // La misma relacion que el sistema anterior guardo con otro nombre ("Claude" y "Anthropic | claude").
                s = existing.stream().filter(x -> x.getEngine() == Engine.LEGACY && !covered.contains(x.getId())
                        && EntityResolver.keyOf(x.getService(), null).merchantKey().equals(merchantKey(d.key()))).findFirst().orElse(null);
                if (s != null && byKey.containsKey(d.key())) s = null;
            }
            if (s != null && s.isDismissed()) {
                covered.add(s.getId());
                continue;
            }
            if (!d.shown()) {
                if (s != null && s.getEngine() == Engine.SIE && !s.isUserConfirmed()) {
                    s.setRequiresReview(true);
                    s.setConfidence(d.score());
                    s.setConfidenceLevel(d.level());
                    s.setUpdatedAt(now);
                    covered.add(s.getId());
                }
                continue;
            }
            if (s == null) {
                s = new Subscription();
                s.setUserId(userId);
            }
            fill(s, d, now);
            subscriptions.save(s);
            if (s.getId() != null) covered.add(s.getId());
            byKey.put(d.key(), s);
        }
        for (Subscription s : existing) {
            if (s.getEngine() == Engine.LEGACY && !s.isDismissed() && !s.isUserConfirmed() && !covered.contains(s.getId())) {
                s.setRequiresReview(true);
                s.setUpdatedAt(now);
            }
        }
    }

    private void fill(Subscription s, EntityDecision d, LocalDateTime now) {
        s.setServiceKey(d.key());
        s.setService(cut(d.service(), 80));
        s.setProduct(cut(d.product(), 80));
        s.setSenderDomain(cut(d.domain(), 120));
        s.setAmount(d.amount());
        s.setCurrency(d.currency() == null ? "PEN" : d.currency());
        s.setPeriod(d.period());
        s.setLastChargeDate(d.lastPayment());
        s.setEvidenceCount(d.messageIds().size() + (int) d.evidence().stream().filter(e -> "RULE".equals(e.source())).count());
        s.setSource(d.messageIds().isEmpty() ? Source.MOVEMENTS : Source.EMAIL);
        s.setKind(d.kind());
        s.setConfidence(d.score());
        s.setConfidenceLevel(d.level());
        s.setRequiresReview(!s.isUserConfirmed() && (d.level() != Confidence.HIGH || d.review()));
        s.setAccessUntil(d.accessUntil());
        s.setTrialEnds(d.trialEnds());
        s.setFirstDetected(d.firstDetected());
        s.setLastEvent(d.lastEvent());
        s.setLastEventDate(d.lastEventDate());
        s.setEngine(Engine.SIE);
        s.setEvidence(evidenceJson(d));
        boolean cancelledByUser = s.getUserCancelledAt() != null
                && (d.lastPayment() == null || !d.lastPayment().isAfter(s.getUserCancelledAt().toLocalDate()));
        Lifecycle lifecycle = cancelledByUser ? Lifecycle.CANCELLED : d.lifecycle();
        s.setLifecycle(lifecycle);
        s.setBilling(d.billing());
        s.setStatus(legacyStatus(lifecycle, d.billing()));
        s.setNextExpectedDate(cancelledByUser ? null : d.nextBilling());
        if (!cancelledByUser) s.setUserCancelledAt(null);
        s.setUpdatedAt(now);
    }

    /** El estado de antes, para lo que todavia lo usa (avisos, asistente, la app del celular). */
    public static Status legacyStatus(Lifecycle lifecycle, Subscription.Billing billing) {
        if (lifecycle == Lifecycle.CANCELLED || lifecycle == Lifecycle.EXPIRED) return Status.CANCELLED;
        if (billing == Subscription.Billing.PAYMENT_FAILED || billing == Subscription.Billing.PAST_DUE) return Status.PAYMENT_FAILED;
        if (lifecycle == Lifecycle.ACTIVE) return Status.ACTIVE;
        return Status.MAYBE_EXPIRED;
    }

    private String evidenceJson(EntityDecision d) {
        List<EvidenceView> all = new ArrayList<>(views(d.evidence(), 8));
        String s = json.writeValueAsString(all);
        while (s.length() > MAX_EVIDENCE_JSON && !all.isEmpty()) {
            all.removeLast();
            s = json.writeValueAsString(all);
        }
        return s;
    }

    public List<EvidenceView> evidenceOf(Subscription s) {
        if (s.getEvidence() == null || s.getEvidence().isBlank()) return List.of();
        try {
            return json.readValue(s.getEvidence(), new TypeReference<List<EvidenceView>>() { });
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    static String merchantKey(String entityKey) {
        int bar = entityKey.indexOf(" | ");
        return bar < 0 ? entityKey : entityKey.substring(0, bar);
    }
}
