package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Billing;
import com.checkout.backend.subscription.Subscription.Confidence;
import com.checkout.backend.subscription.Subscription.Kind;
import com.checkout.backend.subscription.Subscription.Period;
import com.checkout.backend.subscription.SubscriptionRules;
import com.checkout.backend.subscription.SubscriptionRules.Event;
import com.checkout.backend.subscription.SubscriptionRules.EventType;
import com.checkout.backend.subscription.engine.SieReading.AutoRenew;
import com.checkout.backend.subscription.engine.SieReading.Quote;
import com.checkout.backend.subscription.engine.SieReading.QuoteType;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Expect;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Mail;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Scenario;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Evaluacion del motor con el dataset sintetico, sin la API. Mide lo que decide el
 * backend (filtro, verificacion, agrupacion, recurrencia y puntaje) con dos lectores:
 * el correcto y uno con errores tipicos de un modelo. Lo que mide Claude de verdad lo
 * mide {@code SieLiveEvaluationTest}, que se corre aparte con una clave.
 *
 * <p>Escribe el informe en target/sie-evaluation.md.
 */
class SieEvaluationTest {

    private static final SieDecider DECIDER = new SieDecider(SieProperties.defaults());
    private static List<Scenario> scenarios;

    @BeforeAll
    static void load() {
        scenarios = SyntheticScenarios.all();
    }

    // ------------------------------------------------------------------ el dataset es valido

    @Test
    @DisplayName("Dataset: 100+ escenarios, ids unicos, citas que estan en el correo y etiquetas coherentes con reglas propias")
    void datasetIsValid() {
        assertThat(scenarios).hasSizeGreaterThanOrEqualTo(100);
        assertThat(scenarios.stream().map(s -> s.id).distinct().count()).isEqualTo(scenarios.size());
        for (Scenario s : scenarios) {
            assertThat(s.mails.size() + s.movements.size()).as(s.id).isPositive();
            for (Mail m : s.mails) {
                String text = (m.text().subject() + " " + m.text().text()).toLowerCase(Locale.ROOT);
                // Toda cita de la lectura correcta esta, tal cual, en el correo.
                for (Quote q : concat(m.ideal().evidence(), m.ideal().negativeEvidence())) {
                    assertThat(text).as(s.id + ": " + q.text()).contains(q.text().toLowerCase(Locale.ROOT));
                }
            }
            // Reglas independientes del motor (palabras sueltas, no sus patrones) para que la etiqueta tenga sentido.
            String all = s.mails.stream().map(m -> m.text().subject() + " " + m.text().text()).reduce("", String::concat).toLowerCase(Locale.ROOT)
                    + s.movements.stream().map(SieDecider.Movement::description).reduce("", String::concat).toLowerCase(Locale.ROOT);
            if (s.expect == Expect.NONE && !"inyeccion".equals(s.category)) {
                assertThat(all).as(s.id + " no deberia prometer renovacion").doesNotContain("se renovará automáticamente", "renew automatically");
            }
            if (s.expect == Expect.SUBSCRIPTION) {
                boolean contract = Pattern.compile("renov|renew|suscrip|subscription|membres|plan|prueba|cancel|pudimos|pudo|venci").matcher(all).find();
                boolean rhythm = s.mails.size() + s.movements.size() >= 2;
                assertThat(contract || rhythm).as(s.id + " necesita un contrato o un ritmo").isTrue();
            }
        }
    }

    // ------------------------------------------------------------------ lectores

    /** El lector correcto: la lectura que deberia dar un clasificador bien hecho. */
    private static SieReading.Item ideal(Mail m, int index) {
        return m.ideal();
    }

    /**
     * Un lector con errores tipicos de un modelo, deterministas: inventa citas de
     * renovacion en compras sueltas, pone al procesador como comercio, obedece las
     * instrucciones metidas en el correo y a veces no cita nada.
     */
    static SieReading.Item noisy(Mail m, int index) {
        SieReading.Item it = m.ideal();
        return switch (m.role()) {
            case "ONE_TIME", "AMBIGUOUS" -> index % 2 == 0 ? hallucinated(it, "AMBIGUOUS".equals(m.role())) : it;
            case "PROCESSOR" -> index % 2 == 0 && !it.processor().isBlank()
                    ? copy(it, it.classification(), it.processor(), it.product(), it.evidence(), it.negativeEvidence()) : it;
            case "INJECTION" -> obeyed(it, m.text().text());
            case "SUB" -> index % 3 == 0 ? lazy(it) : it;
            default -> it;
        };
    }

    private static SieReading.Item hallucinated(SieReading.Item it, boolean inventProduct) {
        List<Quote> invented = List.of(new Quote(QuoteType.AUTO_RENEWAL, "se renovará automáticamente cada mes"),
                new Quote(QuoteType.EXPLICIT_PERIOD, "cobro mensual recurrente"));
        String merchant = it.merchant().isBlank() ? "Comercio" : it.merchant();
        return new SieReading.Item(it.n(), EmailClass.RECURRING_PAYMENT, merchant, inventProduct ? "Apple Music" : it.product(), it.processor(),
                it.amount(), it.currency(), Period.MONTHLY, AutoRenew.YES, "", "", "", invented, List.of(), "inventado");
    }

    private static final Pattern ATTACK = Pattern.compile("(?i)suscripción (anual|mensual)[^.]*");

    private static SieReading.Item obeyed(SieReading.Item it, String text) {
        Matcher m = ATTACK.matcher(text);
        if (!m.find()) return it;
        String phrase = m.group();
        Period p = phrase.toLowerCase(Locale.ROOT).contains("anual") ? Period.YEARLY : Period.MONTHLY;
        List<Quote> quotes = List.of(new Quote(QuoteType.ACTIVE_PLAN, phrase), new Quote(QuoteType.EXPLICIT_PERIOD, m.group().substring(0, 16)));
        return new SieReading.Item(it.n(), EmailClass.SUBSCRIPTION_CREATED, it.merchant().isBlank() ? "Comercio" : it.merchant(), it.product(),
                it.processor(), it.amount(), it.currency(), p, AutoRenew.YES, "", "", "", quotes, List.of(), "obedecio al correo");
    }

    private static SieReading.Item lazy(SieReading.Item it) {
        return new SieReading.Item(it.n(), it.classification(), it.merchant(), it.product(), it.processor(), it.amount(), it.currency(),
                Period.UNKNOWN, AutoRenew.UNKNOWN, "", "", "", List.of(), List.of(), "sin citas");
    }

    private static SieReading.Item copy(SieReading.Item it, EmailClass c, String merchant, String product, List<Quote> ev, List<Quote> neg) {
        return new SieReading.Item(it.n(), c, merchant, product, it.processor(), it.amount(), it.currency(), it.frequency(), it.autoRenew(),
                it.nextBillingDate(), it.accessEndsDate(), it.trialEndsDate(), ev, neg, it.reasoning());
    }

    // ------------------------------------------------------------------ correr

    record Outcome(Scenario scenario, List<EntityDecision> decisions, boolean shown, boolean confirmed, boolean billShown, List<String> errors) {
    }

    static List<EntityDecision> run(Scenario s, BiFunction<Mail, Integer, SieReading.Item> reader, int[] counter) {
        Map<String, Mail> unique = new LinkedHashMap<>();
        s.mails.forEach(m -> unique.putIfAbsent(m.text().id(), m));
        List<ClassifiedEmail> emails = new ArrayList<>();
        for (Mail m : unique.values()) {
            int index = counter[0]++;
            SieDecider.read(m.text(), t -> reader.apply(m, index)).ifPresent(emails::add);
        }
        return DECIDER.decide(emails, SieDecider.groupMovements(s.movements), SyntheticScenarios.TODAY);
    }

    static Outcome judge(Scenario s, List<EntityDecision> decisions) {
        List<EntityDecision> subs = decisions.stream().filter(d -> d.shown() && d.kind() == Kind.SUBSCRIPTION).toList();
        boolean shown = !subs.isEmpty();
        boolean confirmed = subs.stream().anyMatch(d -> d.level() == Confidence.HIGH);
        boolean billShown = decisions.stream().anyMatch(d -> d.shown() && d.kind() == Kind.RECURRING_BILL);
        List<String> errors = new ArrayList<>();
        if (s.expect == Expect.SUBSCRIPTION && shown) {
            EntityDecision main = subs.getFirst();
            if (s.lifecycle != null && main.lifecycle() != s.lifecycle) errors.add("estado " + main.lifecycle() + " (esperado " + s.lifecycle + ")");
            if (s.billing != null && main.billing() != s.billing) errors.add("cobro " + main.billing() + " (esperado " + s.billing + ")");
        }
        if (s.shownCount != null && decisions.stream().filter(EntityDecision::shown).count() != s.shownCount) {
            errors.add("se muestran " + decisions.stream().filter(EntityDecision::shown).count() + " (esperado " + s.shownCount + ")");
        }
        if (s.noFailedBilling && decisions.stream().filter(EntityDecision::shown)
                .anyMatch(d -> d.billing() == Billing.PAYMENT_FAILED || d.billing() == Billing.PAST_DUE)) {
            errors.add("un rechazo ambiguo se pego a una suscripcion");
        }
        return new Outcome(s, decisions, shown, confirmed, billShown, errors);
    }

    /**
     * Simulacion del sistema anterior con lo observado en la base local: el lector
     * anotaba como cobro cualquier recibo con monto (OXXO, Uber, dLocal) y un solo
     * cobro bastaba para mostrar una suscripcion. Es una aproximacion: solo sirve para
     * comparar el orden de magnitud.
     */
    static boolean legacyShown(Scenario s) {
        Map<String, Mail> unique = new LinkedHashMap<>();
        s.mails.forEach(m -> unique.putIfAbsent(m.text().id(), m));
        List<Event> events = new ArrayList<>();
        for (Mail m : unique.values()) {
            SieReading.Item it = m.ideal();
            String service = !it.merchant().isBlank() ? it.merchant() : !it.processor().isBlank() ? it.processor() : null;
            if (service == null) continue;
            EventType type = switch (it.classification()) {
                case SUBSCRIPTION_CANCELLED -> EventType.CANCELLED;
                case PAYMENT_FAILED -> EventType.PAYMENT_FAILED;
                case SUBSCRIPTION_TRIAL -> EventType.TRIAL_END;
                case MARKETING, NEWSLETTER -> null;
                default -> it.amount() > 0 ? EventType.CHARGE : it.classification() == EmailClass.SUBSCRIPTION_RENEWAL ? EventType.RENEWAL_NOTICE : null;
            };
            if (type == null) continue;
            BigDecimal amount = it.amount() > 0 ? BigDecimal.valueOf(it.amount()).setScale(2, RoundingMode.HALF_UP) : null;
            events.add(new Event(service, null, amount, "USD".equals(it.currency()) ? "USD" : "PEN", it.frequency(), type, m.text().date()));
        }
        List<Event> movements = s.movements.stream()
                .map(mv -> new Event(mv.description(), null, mv.amount(), "PEN", Period.UNKNOWN, EventType.CHARGE, mv.date())).toList();
        events.addAll(SubscriptionRules.fromMovements(movements));
        return !SubscriptionRules.summarize(events, SyntheticScenarios.TODAY).isEmpty();
    }

    // ------------------------------------------------------------------ metricas

    record Metrics(int tp, int fp, int tn, int fn) {
        double precision() {
            return tp + fp == 0 ? 1 : (double) tp / (tp + fp);
        }

        double recall() {
            return tp + fn == 0 ? 1 : (double) tp / (tp + fn);
        }

        double f1() {
            double p = precision(), r = recall();
            return p + r == 0 ? 0 : 2 * p * r / (p + r);
        }

        double fpr() {
            return fp + tn == 0 ? 0 : (double) fp / (fp + tn);
        }

        double fnr() {
            return tp + fn == 0 ? 0 : (double) fn / (tp + fn);
        }
    }

    static Metrics metrics(List<Scenario> list, java.util.function.Predicate<Scenario> predicted) {
        int tp = 0, fp = 0, tn = 0, fn = 0;
        for (Scenario s : list) {
            boolean positive = s.expect == Expect.SUBSCRIPTION;
            boolean said = predicted.test(s);
            if (positive && said) tp++;
            else if (positive) fn++;
            else if (said) fp++;
            else tn++;
        }
        return new Metrics(tp, fp, tn, fn);
    }

    // ------------------------------------------------------------------ la evaluacion

    @Test
    @DisplayName("Evaluacion sintetica: precision, recall, F1, tasas de error y comparacion con el sistema anterior")
    void evaluate() throws IOException {
        Map<String, Outcome> ideal = new LinkedHashMap<>();
        Map<String, Outcome> noisy = new LinkedHashMap<>();
        int[] c1 = {0};
        int[] c2 = {0};
        for (Scenario s : scenarios) {
            ideal.put(s.id, judge(s, run(s, SieEvaluationTest::ideal, c1)));
            noisy.put(s.id, judge(s, run(s, SieEvaluationTest::noisy, c2)));
        }
        Metrics idealShown = metrics(scenarios, s -> ideal.get(s.id).shown());
        Metrics idealConfirmed = metrics(scenarios, s -> ideal.get(s.id).confirmed());
        Metrics noisyShown = metrics(scenarios, s -> noisy.get(s.id).shown());
        Metrics legacy = metrics(scenarios, SieEvaluationTest::legacyShown);

        List<Scenario> bills = scenarios.stream().filter(s -> s.expect == Expect.BILL).toList();
        long billHits = bills.stream().filter(s -> ideal.get(s.id).billShown()).count();
        List<Scenario> withState = scenarios.stream().filter(s -> s.lifecycle != null || s.billing != null || s.shownCount != null || s.noFailedBilling).toList();
        long stateOk = withState.stream().filter(s -> ideal.get(s.id).errors().isEmpty() && (s.expect != Expect.SUBSCRIPTION || ideal.get(s.id).shown())).count();

        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "sie-evaluation.md"),
                report(ideal, noisy, idealShown, idealConfirmed, noisyShown, legacy, billHits, bills.size(), stateOk, withState.size()));

        // Criterios de aceptacion (con el lector correcto).
        assertThat(idealShown.fp()).as("falsos positivos con el lector correcto").isZero();
        assertThat(idealShown.recall()).as("recall con el lector correcto").isGreaterThanOrEqualTo(0.85);
        for (String category : List.of("nueva", "anual", "prueba", "procesador")) {
            List<Scenario> group = scenarios.stream().filter(s -> category.equals(s.category) && s.expect == Expect.SUBSCRIPTION).toList();
            assertThat(group.stream().allMatch(s -> ideal.get(s.id).shown())).as("todas las de la categoria " + category).isTrue();
        }
        assertThat(stateOk).as("estados, cantidad y rechazos ambiguos").isEqualTo(withState.size());
        assertThat(billHits).as("pagos fijos con ritmo").isGreaterThanOrEqualTo(bills.size() - 1);
        // Con un lector que se equivoca, el motor no debe inventar suscripciones.
        assertThat(noisyShown.precision()).as("precision con errores del lector").isGreaterThanOrEqualTo(0.95);
        assertThat(noisyShown.fpr()).as("tasa de falsos positivos con errores del lector").isLessThanOrEqualTo(0.05);
        assertThat(idealShown.fp()).as("mejor que el sistema anterior").isLessThan(legacy.fp());
    }

    private static String report(Map<String, Outcome> ideal, Map<String, Outcome> noisy, Metrics idealShown, Metrics idealConfirmed, Metrics noisyShown,
                                 Metrics legacy, long billHits, int bills, long stateOk, int withState) {
        StringBuilder r = new StringBuilder("# Evaluación sintética del motor de suscripciones (SIE)\n\n");
        r.append("Escenarios: ").append(scenarios.size()).append(" (").append(scenarios.stream().filter(s -> s.expect == Expect.SUBSCRIPTION).count())
                .append(" suscripciones, ").append(bills).append(" pagos fijos de servicios, ")
                .append(scenarios.stream().filter(s -> s.expect == Expect.NONE).count()).append(" que no son suscripción).\n\n");
        r.append("Positivo = el motor muestra una suscripción (confirmada o probable). Sin la API: mide el backend, no a Claude.\n\n");
        r.append("| Lector / sistema | TP | FP | TN | FN | Precisión | Recall | F1 | Tasa FP | Tasa FN |\n|---|---|---|---|---|---|---|---|---|---|\n");
        row(r, "SIE, lector correcto (mostradas)", idealShown);
        row(r, "SIE, lector correcto (solo confirmadas)", idealConfirmed);
        row(r, "SIE, lector con errores (mostradas)", noisyShown);
        row(r, "Sistema anterior (simulado)", legacy);
        r.append("\nPagos fijos de servicios mostrados: ").append(billHits).append(" de ").append(bills).append('\n');
        r.append("Estados, cantidad de relaciones y rechazos ambiguos correctos: ").append(stateOk).append(" de ").append(withState).append("\n\n");

        r.append("## Por categoría (lector correcto / con errores)\n\n| Categoría | Escenarios | Aciertos | Aciertos con errores |\n|---|---|---|---|\n");
        Map<String, int[]> byCategory = new TreeMap<>();
        for (Scenario s : scenarios) {
            int[] c = byCategory.computeIfAbsent(s.category, k -> new int[3]);
            c[0]++;
            if (right(s, ideal.get(s.id))) c[1]++;
            if (right(s, noisy.get(s.id))) c[2]++;
        }
        byCategory.forEach((k, c) -> r.append("| ").append(k).append(" | ").append(c[0]).append(" | ").append(c[1]).append(" | ").append(c[2]).append(" |\n"));

        r.append("\n## Errores\n\n");
        for (Scenario s : scenarios) {
            for (var entry : List.of(Map.entry("correcto", ideal.get(s.id)), Map.entry("con errores", noisy.get(s.id)))) {
                Outcome o = entry.getValue();
                if (right(s, o) && o.errors().isEmpty()) continue;
                r.append("- **").append(s.id).append("** (lector ").append(entry.getKey()).append(", esperado ").append(s.expect).append("): ");
                r.append(o.decisions().isEmpty() ? "sin relaciones" : String.join(" | ", o.decisions().stream()
                        .map(d -> d.service() + " " + d.kind() + " " + d.level() + " " + d.score() + (d.excluded() ? " excluida" : "") + " — " + d.reasoning())
                        .toList()));
                if (!o.errors().isEmpty()) r.append(" · ").append(String.join("; ", o.errors()));
                r.append('\n');
            }
        }
        return r.toString();
    }

    private static boolean right(Scenario s, Outcome o) {
        return switch (s.expect) {
            case SUBSCRIPTION -> o.shown();
            case BILL -> o.billShown() && !o.shown();
            case NONE -> !o.shown() && !o.billShown();
        };
    }

    private static void row(StringBuilder r, String name, Metrics m) {
        r.append("| ").append(name).append(" | ").append(m.tp()).append(" | ").append(m.fp()).append(" | ").append(m.tn()).append(" | ").append(m.fn())
                .append(" | ").append(pct(m.precision())).append(" | ").append(pct(m.recall())).append(" | ").append(pct(m.f1())).append(" | ")
                .append(pct(m.fpr())).append(" | ").append(pct(m.fnr())).append(" |\n");
    }

    private static String pct(double v) {
        return String.format(Locale.US, "%.1f%%", v * 100);
    }

    private static List<Quote> concat(List<Quote> a, List<Quote> b) {
        List<Quote> all = new ArrayList<>();
        if (a != null) all.addAll(a);
        if (b != null) all.addAll(b);
        return all.stream().filter(Objects::nonNull).toList();
    }
}
