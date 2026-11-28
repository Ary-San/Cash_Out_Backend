package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.Subscription.Period;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Un correo ya clasificado y verificado: lo que quedo de la lectura de Claude
 * despues de comprobarla contra el texto (o lo que decidieron las reglas sin
 * llamar a Claude). Es lo que se guarda en cache por correo; el texto no.
 *
 * @param origin   CLAUDE o RULE
 * @param autoRenew true / false si el correo lo dice; null si no
 * @param review   algo no cuadro (citas inventadas, instrucciones para la IA): no se da por seguro
 */
public record ClassifiedEmail(
        String messageId,
        LocalDate date,
        String senderDomain,
        EmailClass classification,
        String merchant,
        String product,
        String processor,
        BigDecimal amount,
        String currency,
        Period frequency,
        Boolean autoRenew,
        LocalDate nextBillingDate,
        LocalDate accessEnds,
        LocalDate trialEnds,
        List<Evidence> evidence,
        List<Evidence> negative,
        boolean review,
        String origin,
        String note) {

    public ClassifiedEmail {
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        negative = negative == null ? List.of() : List.copyOf(negative);
    }

    public boolean has(EvidenceType type) {
        return evidence.stream().anyMatch(e -> e.type() == type) || negative.stream().anyMatch(e -> e.type() == type);
    }

    /** Lo decidieron las reglas sin llamar a Claude. */
    public static ClassifiedEmail byRule(MailText mail, String senderDomain, EmailClass classification, String merchant,
                                         List<Evidence> negative, String note) {
        return new ClassifiedEmail(mail.id(), mail.date(), senderDomain, classification, merchant, null, null, null, null,
                Period.UNKNOWN, null, null, null, null, List.of(), negative, false, "RULE", note);
    }
}
