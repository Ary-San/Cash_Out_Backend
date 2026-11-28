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
            case SERVICE -> servicePayment(body).orElse(merchant.map(m -> "Pago de " + m).orElse("Pago de servicio"));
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
    /** Los campos de la constancia del BCP: etiqueta y valor (en la misma linea o en la siguiente). */
    private static final Pattern FIELD_LABELS = Pattern.compile(
            "(empresa|servicio|titular del servicio|c[oó]digo de usuario|cuenta de origen|monto total|fecha y hora|doc\\.? pago"
                    + "|vencimiento|importe|cargo fijo|mora|operaci[oó]n realizada|n[uú]mero de operaci[oó]n)\\s*:",
            Pattern.CASE_INSENSITIVE);
    /** "01 PAGO SOLES", "PAGO", "02 PAGO DOLARES": no dicen que servicio es. */
    private static final Pattern GENERIC_SERVICE = Pattern.compile("^(\\d+\\s+)?pago(\\s+(soles|d[oó]lares|s/|us\\$))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DUE_DATE = Pattern.compile("(\\d{1,2})/(\\d{1,2})/(\\d{4})");
    private static final String[] MONTHS = {"enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre",
            "octubre", "noviembre", "diciembre"};

    /**
     * Constancia de pago de servicio del BCP (formato real, correo de Ary del 28/11/2026):
     * "Empresa: WIN INTERNET", "Servicio: 01 PAGO SOLES", "Vencimiento: 28/11/2026",
     * "Monto total: S/ 58.65". Queda "Pago de WIN Internet (noviembre 2026)": la empresa y
     * el mes del recibo. El titular, el codigo de usuario y la tarjeta no se usan.
     */
    static Optional<String> servicePayment(String body) {
        Optional<String> company = field(body, "empresa");
        if (company.isEmpty()) {
            return Optional.empty();
        }
        String name = com.checkout.backend.assistant.classifier.MerchantDirectory.find(company.get())
                .map(com.checkout.backend.assistant.classifier.MerchantDirectory.Merchant::name)
                .orElse(BankNoticeReader.titleCase(company.get()));
        // "*01 PAGO SOLES*": los asteriscos del correo no cambian que el servicio no dice nada.
        String service = field(body, "servicio").map(s -> s.replaceAll("[*_]", "").strip()).filter(s -> !GENERIC_SERVICE.matcher(s).matches())
                .filter(s -> !s.equalsIgnoreCase(company.get())).map(s -> s.toLowerCase(Locale.ROOT)).orElse(null);
        String month = field(body, "vencimiento").flatMap(BankEmailReader::monthOf).orElse(null);
        return Optional.of("Pago de " + name + (service == null ? "" : " · " + service) + (month == null ? "" : " (" + month + ")"));
    }

    /** El valor de una etiqueta: lo que sigue en su linea o, si esta vacio, la linea siguiente. */
    static Optional<String> field(String body, String label) {
        // Cada etiqueta en su propia linea, aunque el HTML las haya dejado juntas.
        String[] lines = FIELD_LABELS.matcher(body).replaceAll("\n$0").split("\n");
        Pattern start = Pattern.compile("^\\s*" + label + "\\s*:\\s*(.*)$", Pattern.CASE_INSENSITIVE);
        for (int i = 0; i < lines.length; i++) {
            Matcher m = start.matcher(lines[i]);
            if (!m.matches()) continue;
            String value = m.group(1).strip();
            for (int j = i + 1; value.isEmpty() && j < lines.length; j++) {
                if (FIELD_LABELS.matcher(lines[j]).lookingAt()) break;
                value = lines[j].strip();
            }
            if (value.length() >= 2 && value.length() <= 60) return Optional.of(value);
            return Optional.empty();
        }
        return Optional.empty();
    }

    /** "28/11/2026" -> "noviembre 2026". */
    static Optional<String> monthOf(String date) {
        Matcher m = DUE_DATE.matcher(date);
        if (!m.find()) return Optional.empty();
        int month = Integer.parseInt(m.group(2));
        return month >= 1 && month <= 12 ? Optional.of(MONTHS[month - 1] + " " + m.group(3)) : Optional.empty();
    }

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
