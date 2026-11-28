package com.checkout.backend.subscription.engine;

import com.checkout.backend.subscription.SubscriptionRules;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Junta los correos de una misma relacion de facturacion. No agrupa por remitente:
 * agrupa por proveedor canonico (directorio y alias) y producto. Dos productos de la
 * misma empresa (Google One y Google AI Pro) son dos suscripciones.
 */
public final class EntityResolver {

    private EntityResolver() {
    }

    /** Como se resolvio cada correo: con producto, solo por proveedor, o sin poder decidir. */
    public enum Match { EXACT, MERCHANT_ONLY, AMBIGUOUS }

    /** @param key "anthropic | claude": la clave que se guarda (service_key). */
    public record Key(String merchantKey, String productKey, String merchant, String product) {
        public String value() {
            String k = productKey.isEmpty() ? merchantKey : merchantKey + " | " + productKey;
            return k.length() > 80 ? k.substring(0, 80) : k;
        }

        public String display() {
            if (product == null || product.isBlank()) return merchant;
            return SieText.norm(product).startsWith(SieText.norm(merchant)) ? product : merchant + " " + product;
        }
    }

    /** Planes del mismo producto: cambiar de Individual a Familiar no es otra suscripcion. */
    private static final Set<String> TIER_WORDS = Set.of("individual", "familiar", "family", "duo", "estudiante", "student", "estudiantes",
            "basico", "basic", "estandar", "standard", "mensual", "anual", "monthly", "annual", "yearly", "plan", "suscripcion",
            "subscription", "membresia", "membership", "con", "sin", "anuncios", "ads", "de", "del", "la", "el", "the", "tu", "your",
            "gb", "tb", "mes", "month", "ano", "year");

    public static Key keyOf(String merchant, String product) {
        String canonical = MerchantContext.canonical(merchant);
        String merchantKey = SubscriptionRules.key(canonical);
        String rawProduct = product == null || product.isBlank() ? MerchantContext.impliedProduct(merchant).orElse("") : product;
        Set<String> merchantWords = new LinkedHashSet<>(Arrays.asList(merchantKey.split(" ")));
        merchantWords.addAll(Arrays.asList(SieText.norm(merchant).split(" ")));
        String productKey = Arrays.stream(SieText.norm(rawProduct).split(" "))
                .filter(w -> !w.isEmpty() && !merchantWords.contains(w) && !TIER_WORDS.contains(w) && !w.matches("\\d+"))
                .collect(Collectors.joining(" "));
        return new Key(merchantKey, productKey, canonical, rawProduct.isBlank() ? null : rawProduct.strip());
    }

    /** Un grupo de correos de la misma relacion, y con que seguridad se juntaron. */
    public record Group(Key key, List<ClassifiedEmail> emails, Match match) {
    }

    /**
     * Agrupa: primero por proveedor; dentro, por producto. Un correo sin producto se
     * suma al unico producto conocido de ese proveedor; si hay varios, queda aparte como
     * AMBIGUOUS (no actualiza nada por su cuenta).
     */
    public static List<Group> group(List<ClassifiedEmail> emails) {
        Map<String, List<ClassifiedEmail>> byMerchant = new LinkedHashMap<>();
        Map<String, Key> keys = new LinkedHashMap<>();
        for (ClassifiedEmail e : emails) {
            if (!e.classification().billingRelationship() || e.merchant() == null || e.merchant().isBlank()) continue;
            Key key = keyOf(e.merchant(), e.product());
            if (key.merchantKey().length() < 2) continue;
            keys.put(e.messageId(), key);
            byMerchant.computeIfAbsent(key.merchantKey(), k -> new ArrayList<>()).add(e);
        }
        List<Group> groups = new ArrayList<>();
        for (List<ClassifiedEmail> merchantEmails : byMerchant.values()) {
            Map<String, List<ClassifiedEmail>> byProduct = new LinkedHashMap<>();
            Map<String, Key> productKeys = new LinkedHashMap<>();
            List<ClassifiedEmail> withoutProduct = new ArrayList<>();
            for (ClassifiedEmail e : merchantEmails) {
                Key key = keys.get(e.messageId());
                if (key.productKey().isEmpty()) {
                    withoutProduct.add(e);
                } else {
                    byProduct.computeIfAbsent(key.productKey(), k -> new ArrayList<>()).add(e);
                    productKeys.putIfAbsent(key.productKey(), key);
                }
            }
            if (byProduct.isEmpty()) {
                groups.add(new Group(keys.get(withoutProduct.getFirst().messageId()), withoutProduct, Match.MERCHANT_ONLY));
            } else if (byProduct.size() == 1) {
                String only = byProduct.keySet().iterator().next();
                List<ClassifiedEmail> all = new ArrayList<>(byProduct.get(only));
                all.addAll(withoutProduct);
                groups.add(new Group(productKeys.get(only), all, withoutProduct.isEmpty() ? Match.EXACT : Match.MERCHANT_ONLY));
            } else {
                byProduct.forEach((product, list) -> groups.add(new Group(productKeys.get(product), list, Match.EXACT)));
                if (!withoutProduct.isEmpty()) {
                    groups.add(new Group(keys.get(withoutProduct.getFirst().messageId()), withoutProduct, Match.AMBIGUOUS));
                }
            }
        }
        return groups;
    }
}
