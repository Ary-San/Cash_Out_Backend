package com.checkout.backend.subscription.engine;

import com.checkout.backend.assistant.classifier.MerchantDirectory;
import java.util.List;
import java.util.Optional;

/**
 * El primer filtro, sin IA: lo que se puede descartar con certeza no se le manda a
 * Claude. Ahorra llamadas y evita que una lectura equivocada convierta una compra
 * suelta en suscripcion. Ante la duda, el correo sigue a Claude.
 */
public final class EmailPreFilter {

    private EmailPreFilter() {
    }

    /** @return la clasificacion por regla, o vacio si hay que preguntarle a Claude. */
    public static Optional<ClassifiedEmail> decide(MailText mail, String senderDomain) {
        String subject = SieText.norm(mail.subject());
        String text = SieText.norm(mail.text());
        String from = SieText.norm(mail.from());
        String all = subject + " " + text;

        // Publicidad: asunto de promocion y ningun dato de un cobro.
        if (SieText.promoSubject(subject) && !SieText.billingWords(all)) {
            return Optional.of(ClassifiedEmail.byRule(mail, senderDomain, EmailClass.MARKETING, null,
                    List.of(new Evidence(EvidenceType.MARKETING, "asunto de promocion sin datos de cobro", "RULE", mail.id(), mail.date())),
                    "promocion"));
        }
        // Boletines: remitente de boletin y ningun dato de un cobro.
        if (SieText.newsletterSender(from) && !SieText.billingWords(all)) {
            return Optional.of(ClassifiedEmail.byRule(mail, senderDomain, EmailClass.NEWSLETTER, null,
                    List.of(new Evidence(EvidenceType.NEWSLETTER, "remitente de boletin sin datos de cobro", "RULE", mail.id(), mail.date())),
                    "boletin"));
        }
        // Comercios de compra suelta (restaurantes, taxis, minimarkets) sin un plan de por medio. Se busca en el
        // remitente y el asunto; en el texto solo si es un aviso del banco ("Consumo en TAMBO"), porque palabras
        // como "listo" o "claro" tambien son nombres de negocios.
        String where = mail.from() + " " + mail.subject() + (bank(senderDomain) ? " " + mail.text() : "");
        Optional<MerchantDirectory.Merchant> merchant = MerchantDirectory.find(where);
        if (merchant.isPresent() && MerchantContext.kind(merchant.get().name()) == MerchantContext.Kind.FREQUENT_PURCHASE
                && !SieText.planWords(all) && !MerchantContext.processor(all)) {
            return Optional.of(ClassifiedEmail.byRule(mail, senderDomain, EmailClass.ONE_TIME_PURCHASE, merchant.get().name(),
                    List.of(new Evidence(EvidenceType.FREQUENT_PURCHASE_MERCHANT, merchant.get().display() + ": compra suelta", "RULE", mail.id(), mail.date())),
                    "comercio de compra suelta"));
        }
        return Optional.empty();
    }

    private static final List<String> BANKS = List.of("bcp", "interbank", "bbva", "scotiabank", "yape", "plin", "bancofalabella", "banbif");

    static boolean bank(String senderDomain) {
        if (senderDomain == null) return false;
        String d = senderDomain.toLowerCase(java.util.Locale.ROOT);
        return BANKS.stream().anyMatch(d::contains);
    }
}
