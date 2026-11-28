package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription;
import com.checkout.backend.subscription.SubscriptionRepository;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Lo que sirve para decidir si el motor nuevo esta listo: la comparacion con el
 * sistema anterior (modo sombra) y las metricas que salen de lo que la gente corrige.
 * Las metricas con datos sinteticos viven en las pruebas, aparte.
 */
@Service
public class SieReports {

    /** Una linea de la comparacion: el servicio y el porque. */
    public record Line(String service, String detail) {
    }

    /**
     * @param agreed       los dos la ven como suscripcion
     * @param onlyLegacy   el sistema anterior la tiene y el nuevo no: posibles falsos positivos de antes
     * @param onlySie      el nuevo la encontro y el anterior no
     * @param probable     el nuevo la ve probable: la persona tendria que confirmarla
     * @param mergedDuplicates filas del sistema anterior que el nuevo junta en una sola relacion
     */
    public record Comparison(String mode, LocalDateTime lastRun, List<Line> agreed, List<Line> onlyLegacy, List<Line> onlySie,
                             List<Line> probable, int mergedDuplicates) {
    }

    private final SubscriptionDecisionRepository decisions;
    private final SubscriptionRepository subscriptions;
    private final SubscriptionFeedbackRepository feedback;
    private final JsonMapper json = JsonMapper.builder().build();

    public SieReports(SubscriptionDecisionRepository decisions, SubscriptionRepository subscriptions, SubscriptionFeedbackRepository feedback) {
        this.decisions = decisions;
        this.subscriptions = subscriptions;
        this.feedback = feedback;
    }

    @Transactional(readOnly = true)
    public Comparison compare(Long userId, SubscriptionEngine.Mode mode) {
        SubscriptionDecision.Mode logMode = mode == SubscriptionEngine.Mode.SIE ? SubscriptionDecision.Mode.SIE : SubscriptionDecision.Mode.SHADOW;
        var latest = decisions.findFirstByUserIdAndRunModeAndDecisionScopeOrderByCreatedAtDescIdDesc(userId, logMode, SubscriptionDecision.Scope.ENTITY);
        if (latest.isEmpty()) return new Comparison(mode.name(), null, List.of(), List.of(), List.of(), List.of(), 0);
        List<SubscriptionDecision> run = decisions.findByUserIdAndRunIdAndDecisionScope(userId, latest.get().getRunId(), SubscriptionDecision.Scope.ENTITY);

        Map<String, List<Subscription>> legacy = new LinkedHashMap<>();
        for (Subscription s : subscriptions.findByUserIdOrderByServiceAsc(userId)) {
            if (s.isDismissed() || s.getEngine() != Subscription.Engine.LEGACY) continue;
            legacy.computeIfAbsent(EntityResolver.keyOf(s.getService(), null).merchantKey(), k -> new ArrayList<>()).add(s);
        }
        Map<String, SubscriptionDecision> sieShown = new LinkedHashMap<>();
        Map<String, SubscriptionDecision> sieOther = new LinkedHashMap<>();
        for (SubscriptionDecision d : run) {
            String merchant = SubscriptionEngine.merchantKey(d.getEntityKey());
            if ("CONFIRMED".equals(d.getOutcome()) || "PROBABLE".equals(d.getOutcome())) sieShown.putIfAbsent(merchant, d);
            else sieOther.putIfAbsent(merchant, d);
        }

        List<Line> agreed = new ArrayList<>();
        List<Line> onlyLegacy = new ArrayList<>();
        List<Line> onlySie = new ArrayList<>();
        List<Line> probable = new ArrayList<>();
        int merged = 0;
        for (Map.Entry<String, List<Subscription>> entry : legacy.entrySet()) {
            String names = String.join(" + ", entry.getValue().stream().map(Subscription::getService).toList());
            SubscriptionDecision shown = sieShown.get(entry.getKey());
            if (shown != null) {
                if (entry.getValue().size() > 1) merged += entry.getValue().size() - 1;
                if ("CONFIRMED".equals(shown.getOutcome())) agreed.add(new Line(names, why(shown)));
            } else {
                SubscriptionDecision other = sieOther.get(entry.getKey());
                onlyLegacy.add(new Line(names, other != null ? why(other) : "El motor nuevo no encontró pruebas de un cobro recurrente."));
            }
        }
        for (Map.Entry<String, SubscriptionDecision> entry : sieShown.entrySet()) {
            SubscriptionDecision d = entry.getValue();
            if ("PROBABLE".equals(d.getOutcome())) probable.add(new Line(d.getService(), why(d)));
            if (!legacy.containsKey(entry.getKey())) onlySie.add(new Line(d.getService(), why(d)));
        }
        return new Comparison(mode.name(), latest.get().getCreatedAt(), agreed, onlyLegacy, onlySie, probable, merged);
    }

    private String why(SubscriptionDecision d) {
        if (d.getDetail() == null) return null;
        try {
            JsonNode node = json.readTree(d.getDetail());
            JsonNode why = node.get("why");
            return why == null || why.isNull() ? null : why.asString();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * @param byPrevious      por lo que habia dicho el motor ("SIE HIGH", "SIE MEDIUM", "LEGACY"): cuantas de cada correccion
     * @param precisionSieHigh de lo que el motor confirmo y la gente reviso, que parte era de verdad una suscripcion
     */
    public record Quality(long feedbackTotal, Map<String, Map<String, Long>> byPrevious, Double precisionSieHigh, Double precisionLegacy,
                          long shadowRuns, String note) {
    }

    /** Metricas con correcciones de personas. No son la verdad: solo miden lo que alguien reviso. */
    @Transactional(readOnly = true)
    public Quality quality() {
        Map<String, Map<String, Long>> byPrevious = new TreeMap<>();
        List<SubscriptionFeedback> all = feedback.findAll();
        for (SubscriptionFeedback f : all) {
            String previous = bucket(f.getPreviousLabel());
            byPrevious.computeIfAbsent(previous, k -> new TreeMap<>()).merge(f.getVerdict().name(), 1L, Long::sum);
        }
        return new Quality(all.size(), byPrevious, precision(byPrevious.get("SIE HIGH")), precision(byPrevious.get("LEGACY")),
                decisions.countByRunModeAndDecisionScope(SubscriptionDecision.Mode.SHADOW, SubscriptionDecision.Scope.ENTITY),
                "Basado en correcciones de personas sobre lo que vieron: no cubre lo que nadie revisó y no reemplaza la evaluación sintética.");
    }

    private static String bucket(String label) {
        if (label == null) return "SIN DATO";
        String[] parts = label.split(" ");
        return parts.length >= 2 && "SIE".equals(parts[0]) ? "SIE " + parts[1] : parts[0];
    }

    private static Double precision(Map<String, Long> counts) {
        if (counts == null) return null;
        long yes = counts.getOrDefault("IS_SUBSCRIPTION", 0L);
        long no = counts.getOrDefault("ONE_TIME", 0L);
        return yes + no == 0 ? null : (double) yes / (yes + no);
    }
}
