package com.checkout.backend.subscription.engine;

import com.checkout.backend.ai.assistant.UntrustedText;
import com.checkout.backend.assistant.detected.gmail.BankNoticeReader;
import com.checkout.backend.subscription.Subscription.Period;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Comprueba la lectura de Claude contra el correo. Lo que no se puede comprobar no
 * cuenta: una cita que no esta en el texto, un monto que no aparece, un comercio que
 * no se nombra, una fecha imposible. Claude interpreta; esto decide que creerle.
 */
public final class EvidenceVerifier {

    private EvidenceVerifier() {
    }

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("100000");
    private static final int MAX_QUOTE = 160;
    private static final Set<SieReading.QuoteType> NEGATIVE = Set.of(SieReading.QuoteType.ONE_TIME, SieReading.QuoteType.SINGLE_RECEIPT,
            SieReading.QuoteType.ORDER_OR_TRIP, SieReading.QuoteType.NEWSLETTER, SieReading.QuoteType.MARKETING);

    public static ClassifiedEmail verify(SieReading.Item item, MailText mail, String senderDomain) {
        String body = (mail.subject() == null ? "" : mail.subject()) + "\n" + (mail.text() == null ? "" : mail.text());
        String normalized = SieText.norm(body);
        String normalizedWithSender = normalized + " " + SieText.norm(mail.from());
        List<String> notes = new ArrayList<>();
        EmailClass classification = item.classification() == null ? EmailClass.OTHER : item.classification();
        boolean review = false;

        // Las citas: tienen que estar en el correo y decir lo que su tipo promete.
        List<Evidence> evidence = new ArrayList<>();
        List<Evidence> negative = new ArrayList<>();
        int quoted = 0;
        int rejected = 0;
        int missing = 0;
        int wrongType = 0;
        for (SieReading.Quote q : concat(item.evidence(), item.negativeEvidence())) {
            if (q == null || q.type() == null || q.text() == null) continue;
            quoted++;
            String nq = SieText.norm(q.text());
            boolean present = nq.length() >= 6 && SieText.containsPhrase(normalized, nq);
            boolean fits = SieText.fitsType(q.type(), nq);
            if (!present || !fits || SieText.injection(q.text())) {
                rejected++;
                // Por que se descarto, sin guardar la cita: sirve para ajustar el prompt o los patrones.
                if (!present) missing++;
                else if (!fits) wrongType++;
                continue;
            }
            Evidence e = new Evidence(EvidenceType.valueOf(q.type().name()), quote(q.text()), "EMAIL", mail.id(), mail.date());
            if (NEGATIVE.contains(q.type())) negative.add(e);
            else evidence.add(e);
        }
        if (quoted > 0 && rejected == quoted) {
            // Ninguna cita esta en el correo: no hay pruebas de contrato. Lo que se verifica por su cuenta (el
            // comercio y el monto, abajo) sigue valiendo como un cobro; un "alta" o una "renovacion" sin pruebas
            // queda en eso, un cobro, y el puntaje decide.
            notes.add("citas que no estan en el correo (" + missing + " ausentes, " + wrongType + " de otro tipo)");
            if (classification == EmailClass.SUBSCRIPTION_RENEWAL || classification == EmailClass.SUBSCRIPTION_CREATED
                    || classification == EmailClass.SUBSCRIPTION_TRIAL) {
                classification = EmailClass.RECURRING_PAYMENT;
            }
        } else if (rejected > 0) {
            notes.add(rejected + " cita(s) descartada(s) (" + missing + " ausentes, " + wrongType + " de otro tipo)");
        }

        // Instrucciones para la IA dentro del correo: sus pruebas a favor no cuentan.
        if (SieText.injection(body)) {
            evidence.removeIf(e -> e.type().group() == EvidenceType.Group.CONTRACT);
            negative.add(new Evidence(EvidenceType.INJECTION_ATTEMPT, "instrucciones para la IA en el correo", "RULE", mail.id(), mail.date()));
            notes.add("el correo trae instrucciones para la IA");
            review = true;
        }

        // El comercio tiene que nombrarse en el correo (o en el remitente) y no puede ser el procesador.
        String merchant = clean(item.merchant(), 60);
        String processor = clean(item.processor(), 40);
        if (merchant != null && MerchantContext.processor(merchant)) {
            if (processor == null) processor = merchant;
            merchant = null;
            notes.add("el procesador no es el proveedor");
        }
        if (merchant != null && !named(merchant, normalizedWithSender, senderDomain)) {
            notes.add("el comercio no aparece en el correo");
            merchant = null;
        }
        String product = clean(item.product(), 60);
        if (product != null && !named(product, normalizedWithSender, senderDomain)) product = null;
        if (merchant != null && MerchantContext.appStore(merchant) && product == null && classification.billingRelationship()) {
            // "Apple" o "Google" sin decir que servicio es: no se sabe a que se paga.
            notes.add("tienda de apps sin producto");
            review = true;
        }
        if (merchant == null && classification.billingRelationship()) {
            classification = EmailClass.OTHER;
            review = true;
        }

        // Un cambio de estado necesita su prueba: no se cancela ni se rechaza nada sin cita.
        if (classification == EmailClass.SUBSCRIPTION_CANCELLED && evidence.stream().noneMatch(e -> e.type() == EvidenceType.CANCELLATION)) {
            classification = EmailClass.OTHER;
            notes.add("cancelacion sin prueba");
            review = true;
        }
        if (classification == EmailClass.PAYMENT_FAILED && evidence.stream().noneMatch(e -> e.type() == EvidenceType.PAYMENT_FAILURE)) {
            classification = EmailClass.OTHER;
            notes.add("pago rechazado sin prueba");
            review = true;
        }

        BigDecimal amount = null;
        if (item.amount() > 0 && item.amount() < MAX_AMOUNT.doubleValue()) {
            BigDecimal candidate = BigDecimal.valueOf(item.amount()).setScale(2, RoundingMode.HALF_UP);
            if (BankNoticeReader.amountAppears(candidate, body)) amount = candidate;
            else notes.add("el monto no aparece en el correo");
        }
        String currency = currency(item.currency(), body);
        Boolean autoRenew = item.autoRenew() == SieReading.AutoRenew.YES && evidence.stream().anyMatch(e -> e.type() == EvidenceType.AUTO_RENEWAL)
                ? Boolean.TRUE : item.autoRenew() == SieReading.AutoRenew.NO ? Boolean.FALSE : null;
        Period frequency = item.frequency() == null ? Period.UNKNOWN : item.frequency();
        // La periodicidad solo vale si el correo la dice (con su cita) o hay fecha de proximo cobro.
        if (frequency != Period.UNKNOWN && evidence.stream().noneMatch(e -> e.type() == EvidenceType.EXPLICIT_PERIOD || e.type() == EvidenceType.NEXT_BILLING_DATE)) {
            frequency = Period.UNKNOWN;
        }

        return new ClassifiedEmail(mail.id(), mail.date(), senderDomain, classification, merchant, product, processor, amount, currency,
                frequency, autoRenew, date(item.nextBillingDate(), mail.date()), date(item.accessEndsDate(), mail.date()),
                date(item.trialEndsDate(), mail.date()), evidence, negative, review, "CLAUDE", notes.isEmpty() ? null : String.join("; ", notes));
    }

    private static List<SieReading.Quote> concat(List<SieReading.Quote> a, List<SieReading.Quote> b) {
        List<SieReading.Quote> all = new ArrayList<>();
        if (a != null) all.addAll(a);
        if (b != null) all.addAll(b);
        return all;
    }

    /** El nombre (o alguna palabra suya de 3+ letras) esta en el correo, el remitente o su dominio. */
    static boolean named(String name, String normalizedText, String senderDomain) {
        String n = SieText.norm(name);
        if (n.isEmpty()) return false;
        if (SieText.containsPhrase(normalizedText, n)) return true;
        String domain = senderDomain == null ? "" : senderDomain.toLowerCase(Locale.ROOT);
        for (String word : n.split(" ")) {
            if (word.length() < 3) continue;
            if (SieText.containsPhrase(normalizedText, word) || domain.contains(word)) return true;
        }
        return normalizedText.replace(" ", "").contains(n.replace(" ", ""));
    }

    private static String clean(String text, int max) {
        if (text == null) return null;
        String cleaned = UntrustedText.clean(text, max).replaceAll("[^\\p{L}\\p{N} +&.'-]", "").strip();
        return cleaned.length() < 2 ? null : cleaned;
    }

    private static String quote(String text) {
        String cleaned = UntrustedText.scrub(UntrustedText.clean(text.replaceAll("\\s+", " "), MAX_QUOTE));
        return cleaned == null ? "" : cleaned.strip();
    }

    static String currency(String claimed, String body) {
        if (body.contains("US$") || body.contains("USD")) return "USD";
        if (body.contains("S/")) return "PEN";
        if (claimed != null && claimed.matches("[A-Z]{3}")) return claimed;
        if (body.contains("$")) return "USD";
        return null;
    }

    /** Una fecha razonable: de un año antes a dos despues del correo. Si no, no se usa. */
    static LocalDate date(String text, LocalDate mailDate) {
        if (text == null || text.isBlank()) return null;
        try {
            LocalDate d = LocalDate.parse(text.strip());
            if (d.isBefore(mailDate.minusDays(400)) || d.isAfter(mailDate.plusDays(800))) return null;
            return d;
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
