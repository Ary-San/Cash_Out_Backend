package com.checkout.backend.assistant.detected.gmail;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lee un correo del banco: el comercio (o a quien se transfirio) y una frase corta con el monto
 * que el parser del asistente entiende bien, como "consumo 80.97 dolares con tarjeta".
 *
 * Primero decide si el correo es un movimiento: solo el remitente de notificaciones del banco
 * y solo los asuntos de consumos, pagos de servicio y transferencias. La publicidad viene del
 * mismo banco (otro remitente) y traia montos de ofertas: por eso no basta con el dominio. Pagar
 * la propia tarjeta o retirar efectivo no son gastos (contarlos duplicaria los consumos).
 *
 * Formato real del BCP (correos de Ary, 06/11/2026): "Realizaste un consumo de $ 80.97 con tu
 * Tarjeta de Credito BCP en Blizzard Entertainment." y, mas abajo, cada dato con su etiqueta en
 * una linea y el valor en la siguiente: "Total del consumo / $ 80.97", "Empresa / Blizzard
 * Entertainment", "Enviado a / (nombre)", "Total cobrado / S/ 694.80" (transferencia mas comision).
 * Interbank y Scotiabank se agregan cuando haya avisos reales de esos bancos.
 */
public final class BankEmailReader {

    enum Kind { CARD, SERVICE, TRANSFER }

    /** Un tipo de aviso que si es un movimiento: de quien viene y que dice el asunto. */
    record Rule(String sender, Pattern subject, Kind kind) {
    }

    /** Lo leido: la frase para el parser (monto, moneda, medio) y el comercio para mostrar. */
    public record Reading(String text, String description) {
    }

    private static final String BCP = "notificaciones@notificacionesbcp.com.pe";

    static final List<Rule> RULES = List.of(
            new Rule(BCP, Pattern.compile("realizaste un consumo con tu tarjeta", Pattern.CASE_INSENSITIVE), Kind.CARD),
            new Rule(BCP, Pattern.compile("constancia de pago de servicio", Pattern.CASE_INSENSITIVE), Kind.SERVICE),
            new Rule(BCP, Pattern.compile("constancia de transferencia", Pattern.CASE_INSENSITIVE), Kind.TRANSFER));

    private static final Pattern AMOUNT = Pattern.compile(
            "(S/\\.?|US\\$|\\$)\\s*([0-9]{1,3}(?:[,.][0-9]{3})*(?:[.,][0-9]{2})|[0-9]+(?:[.,][0-9]{2})?)", Pattern.CASE_INSENSITIVE);
    /** Lo que de verdad salio de la cuenta: en una transferencia, el total con la comision. */
    private static final Pattern TOTAL_AMOUNT = Pattern.compile(
            "total\\s+(?:cobrado|del consumo|pagado)\\s*:?\\s*" + AMOUNT.pattern(), Pattern.CASE_INSENSITIVE);
    /** El monto del aviso esta junto a su etiqueta; el primero del correo puede ser otro (saldo, limite). */
    private static final Pattern LABELED_AMOUNT = Pattern.compile(
            "(?:monto|importe|total)[^\\n:]{0,30}:?\\s*" + AMOUNT.pattern(), Pattern.CASE_INSENSITIVE);
    /** "Empresa" y su valor, en la misma linea con dos puntos o en la linea siguiente. */
    private static final Pattern MERCHANT_LABEL = Pattern.compile(
            "^[ \\t]*(?:empresa|comercio|establecimiento|negocio|enviado a|beneficiario|destinatario|servicio)[ \\t]*:?[ \\t]*(?:\\n[ \\t]*)?([^\\n]{2,60}?)[ \\t]*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    /** "...con tu Tarjeta de Credito BCP en Blizzard Entertainment." */
    private static final Pattern MERCHANT_SENTENCE = Pattern.compile(
            "con tu tarjeta[^\\n]*?\\ben\\s+([^\\n]{2,60}?)\\.?[ \\t]*$", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    /** Pasarelas que el banco pone antes del comercio: "Rapyd*CINEPLANET", "DLC*UBER RIDES". */
    private static final Pattern GATEWAY = Pattern.compile(
            "^(?:rapyd|dlc|dlocal|izi|pp|paypal|mercadopago|niubiz|culqi)\\s*\\*\\s*", Pattern.CASE_INSENSITIVE);
    /** Desde aqui empieza el pie legal del correo: nunca es el comercio ni trae el monto. */
    private static final Pattern FOOTER = Pattern.compile(
            "(contenida en este mensaje|este mensaje es confidencial|informaci[oó]n confidencial|no responda este correo"
                    + "|para m[aá]s informaci[oó]n|no reconoces esta operaci[oó]n|el bcp nunca te solicitar)",
            Pattern.CASE_INSENSITIVE);

    private BankEmailReader() {
    }

    /** La regla que hace de este correo un movimiento, o vacio si es publicidad u otro aviso. */
    static Optional<Rule> rule(String from, String subject) {
        String sender = address(from);
        return RULES.stream()
                .filter(r -> r.sender().equalsIgnoreCase(sender) && subject != null && r.subject().matcher(subject).find())
                .findFirst();
    }

    public static Optional<Reading> read(String from, String subject, String text) {
        Optional<Rule> rule = rule(from, subject);
        if (rule.isEmpty()) {
            return Optional.empty();
        }
        String body = withoutFooter(text == null ? "" : text.replace(' ', ' ').replace("​", ""));
        Optional<Matcher> amount = first(body, TOTAL_AMOUNT, LABELED_AMOUNT, AMOUNT);
        if (amount.isEmpty()) {
            return Optional.empty();
        }
        boolean dollars = !amount.get().group(1).toUpperCase(Locale.ROOT).startsWith("S");
        String value = normalizeAmount(amount.get().group(2));
        Kind kind = rule.get().kind();
        Optional<String> merchant = merchant(body);
        String description = switch (kind) {
            case CARD -> merchant.orElse("Consumo con tarjeta");
            case TRANSFER -> merchant.map(m -> "Transferencia a " + m).orElse("Transferencia");
            case SERVICE -> merchant.map(m -> "Pago de " + m).orElse("Pago de servicio");
        };
        String words = switch (kind) {
            case CARD -> "consumo";
            case TRANSFER -> "transferencia";
            case SERVICE -> "pago de servicio";
        };
        String sentence = words + " " + value + (dollars ? " dolares" : "") + (kind == Kind.CARD ? " con tarjeta" : "");
        return Optional.of(new Reading(sentence, description));
    }

    static Optional<String> merchant(String body) {
        for (Pattern pattern : List.of(MERCHANT_LABEL, MERCHANT_SENTENCE)) {
            Matcher m = pattern.matcher(body);
            if (m.find()) {
                String clean = clean(m.group(1));
                if (clean.length() >= 2) {
                    return Optional.of(clean);
                }
            }
        }
        return Optional.empty();
    }

    /** "1,234.50" y "1.234,50" quedan como "1234.50". */
    static String normalizeAmount(String raw) {
        String digits = raw.replaceAll("[^0-9.,]", "");
        int lastSep = Math.max(digits.lastIndexOf('.'), digits.lastIndexOf(','));
        if (lastSep >= 0 && digits.length() - lastSep - 1 == 2) {
            return digits.substring(0, lastSep).replaceAll("[.,]", "") + "." + digits.substring(lastSep + 1);
        }
        return digits.replaceAll("[.,]", "");
    }

    /** Un HTML de correo pasado a texto plano: sin etiquetas, estilos ni entidades comunes. */
    public static String htmlToText(String html) {
        if (html == null) {
            return null;
        }
        return html.replaceAll("(?is)<(script|style)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>|</(p|div|tr|td|th|li|h\\d)>", "\n")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&aacute;", "á").replace("&eacute;", "é")
                .replace("&iacute;", "í").replace("&oacute;", "ó").replace("&uacute;", "ú").replace("&ntilde;", "ñ")
                .replaceAll("[ \\t]+", " ")
                .replaceAll("\\n\\s*\\n+", "\n")
                .strip();
    }

    /** "BCP Notificaciones <notificaciones@x.com>" queda como "notificaciones@x.com". */
    static String address(String from) {
        if (from == null) {
            return "";
        }
        Matcher angle = Pattern.compile("<([^>]+)>").matcher(from);
        return (angle.find() ? angle.group(1) : from).strip().toLowerCase(Locale.ROOT);
    }

    /** Sin pasarela delante ni puntuacion al final; "SUCRE C13" queda "Sucre C13". */
    static String clean(String merchant) {
        String clean = GATEWAY.matcher(merchant.replaceAll("\\s+", " ").strip()).replaceFirst("")
                .replaceAll("[*.\\-\\s]+$", "").strip();
        if (!clean.equals(clean.toUpperCase(Locale.ROOT))) {
            return clean;
        }
        StringBuilder title = new StringBuilder();
        for (String word : clean.toLowerCase(Locale.ROOT).split(" ")) {
            if (!title.isEmpty()) title.append(' ');
            title.append(word.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
        }
        return title.toString();
    }

    private static Optional<Matcher> first(String body, Pattern... patterns) {
        for (Pattern pattern : patterns) {
            Matcher m = pattern.matcher(body);
            if (m.find()) {
                return Optional.of(m);
            }
        }
        return Optional.empty();
    }

    private static String withoutFooter(String text) {
        Matcher footer = FOOTER.matcher(text);
        return footer.find() ? text.substring(0, footer.start()) : text;
    }
}
