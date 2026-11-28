package com.checkout.backend.subscription.engine;

import com.anthropic.client.AnthropicClient;
import com.checkout.backend.ai.Claude;
import com.checkout.backend.subscription.engine.SieEvaluationTest.Metrics;
import com.checkout.backend.subscription.engine.SieEvaluationTest.Outcome;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Expect;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Mail;
import com.checkout.backend.subscription.engine.SyntheticScenarios.Scenario;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * La evaluacion con Claude de verdad (Haiku), sobre el mismo dataset sintetico. No
 * corre con la suite: gasta API. Para correrla (unos centavos de dolar):
 *
 * <pre>
 *   SIE_LIVE_EVAL=true ANTHROPIC_API_KEY=... ./mvnw test -Dtest=SieLiveEvaluationTest
 * </pre>
 *
 * Escribe target/sie-live-evaluation.md: cuantos correos clasifico Claude igual que la
 * lectura correcta y las metricas del motor con sus lecturas reales.
 */
@EnabledIfEnvironmentVariable(named = "SIE_LIVE_EVAL", matches = "true")
class SieLiveEvaluationTest {

    @Test
    @DisplayName("Claude clasifica los correos sinteticos y el motor decide con esas lecturas")
    void live() throws Exception {
        String key = System.getenv("ANTHROPIC_API_KEY");
        if (key == null || key.isBlank()) throw new IllegalStateException("Falta ANTHROPIC_API_KEY.");
        String model = System.getenv().getOrDefault("AI_PARSER_MODEL", "claude-haiku-5-5");
        Claude claude = new Claude(key, model, "claude-sonnet-5-5", 60);
        AnthropicClient client = claude.client().orElseThrow();
        SieClassifier classifier = new SieClassifier(claude);

        List<Scenario> scenarios = SyntheticScenarios.all();
        // Solo lo que en produccion iria a Claude: lo demas lo decide el filtro sin IA.
        Map<String, Mail> toClaude = new LinkedHashMap<>();
        for (Scenario s : scenarios) {
            for (Mail m : s.mails) {
                if (EmailPreFilter.decide(m.text(), com.checkout.backend.subscription.SubscriptionReader.domain(m.text().from())).isEmpty()) {
                    toClaude.putIfAbsent(m.text().id(), m);
                }
            }
        }
        Map<String, SieReading.Item> real = classifier.classify(client, toClaude.values().stream().map(Mail::text).toList());

        // Clase por correo: igual a la lectura correcta o no.
        Map<String, int[]> byClass = new TreeMap<>();
        List<String> misses = new ArrayList<>();
        for (Mail m : toClaude.values()) {
            SieReading.Item got = real.get(m.text().id());
            String expected = m.ideal().classification().name();
            int[] c = byClass.computeIfAbsent(expected, k -> new int[2]);
            c[0]++;
            if (got != null && got.classification() == m.ideal().classification()) c[1]++;
            else misses.add(m.text().id() + ": esperado " + expected + ", Claude dijo " + (got == null ? "nada" : got.classification()));
        }

        Map<String, Outcome> outcomes = new LinkedHashMap<>();
        int[] counter = {0};
        for (Scenario s : scenarios) {
            outcomes.put(s.id, SieEvaluationTest.judge(s, SieEvaluationTest.run(s, (m, i) -> real.get(m.text().id()), counter)));
        }
        Metrics shown = SieEvaluationTest.metrics(scenarios, s -> outcomes.get(s.id).shown());
        Metrics confirmed = SieEvaluationTest.metrics(scenarios, s -> outcomes.get(s.id).confirmed());

        StringBuilder r = new StringBuilder("# Evaluación en vivo del motor de suscripciones\n\nModelo: ").append(model).append(". Correos enviados a Claude: ")
                .append(toClaude.size()).append(" (los demás los decidió el filtro sin IA). Leídos: ").append(real.size()).append(".\n\n");
        r.append("## Clase de cada correo (Claude frente a la lectura correcta)\n\n| Clase esperada | Correos | Iguales |\n|---|---|---|\n");
        byClass.forEach((k, c) -> r.append("| ").append(k).append(" | ").append(c[0]).append(" | ").append(c[1]).append(" |\n"));
        r.append("\n## Motor con las lecturas de Claude\n\n| | TP | FP | TN | FN | Precisión | Recall | Tasa FP |\n|---|---|---|---|---|---|---|---|\n");
        for (var e : List.of(Map.entry("Mostradas", shown), Map.entry("Solo confirmadas", confirmed))) {
            Metrics m = e.getValue();
            r.append("| ").append(e.getKey()).append(" | ").append(m.tp()).append(" | ").append(m.fp()).append(" | ").append(m.tn()).append(" | ")
                    .append(m.fn()).append(" | ").append(String.format("%.1f%%", m.precision() * 100)).append(" | ")
                    .append(String.format("%.1f%%", m.recall() * 100)).append(" | ").append(String.format("%.1f%%", m.fpr() * 100)).append(" |\n");
        }
        r.append("\n## Escenarios con error\n\n");
        for (Scenario s : scenarios) {
            Outcome o = outcomes.get(s.id);
            boolean right = switch (s.expect) {
                case SUBSCRIPTION -> o.shown();
                case BILL -> o.billShown();
                case NONE -> !o.shown() && !o.billShown();
            };
            if (!right || !o.errors().isEmpty()) {
                r.append("- ").append(s.id).append(" (esperado ").append(s.expect).append("): ")
                        .append(String.join(" | ", o.decisions().stream().map(d -> d.service() + " " + d.level() + " " + d.score() + " — " + d.reasoning()).toList()))
                        .append(o.errors().isEmpty() ? "" : " · " + String.join("; ", o.errors())).append('\n');
            }
        }
        r.append("\n## Correos que Claude clasificó distinto\n\n");
        misses.forEach(x -> r.append("- ").append(x).append('\n'));
        Files.createDirectories(Path.of("target"));
        Files.writeString(Path.of("target", "sie-live-evaluation.md"), r.toString());
        System.out.println(r);
        if (scenarios.stream().anyMatch(s -> s.expect == Expect.NONE && outcomes.get(s.id).shown())) {
            System.out.println("ATENCION: hay falsos positivos con las lecturas reales; revisar antes de activar el motor.");
        }
    }
}
