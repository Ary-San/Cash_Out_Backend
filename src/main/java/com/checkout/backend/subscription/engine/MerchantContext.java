package com.checkout.backend.subscription.engine;

import com.checkout.backend.assistant.classifier.MerchantDirectory;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Que tipo de negocio es cada comercio, para el motor de suscripciones. Sale del
 * directorio de negocios conocidos (el mismo que clasifica los gastos).
 */
final class MerchantContext {

    private MerchantContext() {
    }

    enum Kind {
        /** Se compra seguido y suelto: restaurantes, taxis, minimarkets. Comprar ahi tres meses seguidos no es suscripcion. */
        FREQUENT_PURCHASE,
        /** Solo cobra por suscripcion: streaming, musica, nube, gimnasio. */
        SUBSCRIPTION_SERVICE,
        /** Servicios que se pagan cada mes: luz, agua, gas, internet, telefonia. Son pagos fijos, no suscripciones. */
        BILL,
        UNKNOWN
    }

    private static final Set<String> FREQUENT = Set.of("minimarket", "supermercado", "restaurante", "hamburguesas", "comida rápida",
            "pizzería", "pollería", "sanguchería", "cafetería", "panadería", "postres", "chifa", "delivery de comida", "delivery",
            "taxi por app", "transporte público", "grifo", "aerolínea", "cine", "entradas", "farmacia", "clínica",
            "tienda por departamento", "mejoramiento del hogar", "compras en línea", "librería", "librería y útiles");
    private static final Set<String> SUBSCRIPTION = Set.of("streaming", "música", "almacenamiento en la nube", "gimnasio", "idiomas");
    /** De cursos, solo los que cobran por suscripcion: Udemy o Coursera venden cursos sueltos. */
    private static final Set<String> SUBSCRIPTION_NAMES = Set.of("Platzi", "Crehana");
    private static final Set<String> BILLS = Set.of("telefonía", "luz", "agua", "gas", "internet");

    static Kind kind(String merchant) {
        return MerchantDirectory.find(merchant).map(m -> {
            if (FREQUENT.contains(m.kind())) return Kind.FREQUENT_PURCHASE;
            if (SUBSCRIPTION.contains(m.kind()) || SUBSCRIPTION_NAMES.contains(m.name())) return Kind.SUBSCRIPTION_SERVICE;
            if (BILLS.contains(m.kind())) return Kind.BILL;
            return Kind.UNKNOWN;
        }).orElse(Kind.UNKNOWN);
    }

    /** Procesadores de pago: cobran por otro. Nunca son el proveedor de la suscripcion. */
    private static final List<String> PROCESSORS = List.of("dlocal", "stripe", "paypal", "mercado pago", "mercadopago", "payu", "niubiz",
            "culqi", "izipay", "2checkout", "verifone", "paddle", "fastspring", "payoneer", "kushki", "openpay", "adyen", "ebanx");

    static boolean processor(String text) {
        String normalized = SieText.norm(text);
        if (normalized.isEmpty()) return false;
        return PROCESSORS.stream().anyMatch(p -> SieText.containsPhrase(normalized, p) || normalized.replace(" ", "").contains(p.replace(" ", "")));
    }

    /** Tiendas de apps: el que cobra puede ser Apple o Google, pero el servicio puede ser de otro. */
    static boolean appStore(String merchant) {
        String normalized = SieText.norm(merchant);
        return normalized.equals("apple") || normalized.equals("google") || normalized.equals("google play") || normalized.equals("app store");
    }

    /** Nombres distintos del mismo proveedor. */
    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("battle net", "Blizzard"), Map.entry("battlenet", "Blizzard"), Map.entry("blizzard", "Blizzard"),
            Map.entry("blizzard entertainment", "Blizzard"), Map.entry("world of warcraft", "Blizzard"),
            Map.entry("youtube", "YouTube"), Map.entry("google youtube", "YouTube"), Map.entry("youtube premium", "YouTube"),
            Map.entry("hbo", "HBO Max"), Map.entry("max", "HBO Max"), Map.entry("hbo max", "HBO Max"),
            Map.entry("claude", "Anthropic"), Map.entry("claude ai", "Anthropic"), Map.entry("anthropic", "Anthropic"),
            Map.entry("chatgpt", "OpenAI"), Map.entry("openai", "OpenAI"),
            Map.entry("disney plus", "Disney+"), Map.entry("disney", "Disney+"),
            Map.entry("amazon prime", "Amazon"), Map.entry("prime video", "Amazon"), Map.entry("amazon", "Amazon"),
            Map.entry("microsoft 365", "Microsoft"), Map.entry("microsoft", "Microsoft"), Map.entry("office 365", "Microsoft"));

    /** El producto que implica el alias ("Claude" -> producto Claude de Anthropic). */
    private static final Map<String, String> ALIAS_PRODUCT = Map.of(
            "claude", "Claude", "claude ai", "Claude", "chatgpt", "ChatGPT", "world of warcraft", "World of Warcraft",
            "youtube premium", "Premium", "amazon prime", "Prime", "prime video", "Prime", "microsoft 365", "365", "office 365", "365");

    /** El nombre canonico del proveedor: directorio, alias o como venga. */
    static String canonical(String merchant) {
        String normalized = SieText.norm(merchant).replaceAll(" (com|pe|net|org|tv|inc|llc|sac|s a c)$", "");
        if (ALIASES.containsKey(normalized)) return ALIASES.get(normalized);
        Optional<MerchantDirectory.Merchant> known = MerchantDirectory.find(merchant);
        if (known.isPresent()) {
            String name = known.get().name();
            return ALIASES.getOrDefault(SieText.norm(name), name);
        }
        return merchant == null ? "" : merchant.strip();
    }

    static Optional<String> impliedProduct(String merchant) {
        return Optional.ofNullable(ALIAS_PRODUCT.get(SieText.norm(merchant)));
    }
}
