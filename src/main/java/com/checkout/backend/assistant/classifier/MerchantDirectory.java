package com.checkout.backend.assistant.classifier;

import com.checkout.backend.savings.expense.model.ExpenseCategory;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Negocios conocidos en Peru y lo que son. Es lo mas seguro que hay para clasificar:
 * "LISTO UTEC" es Listo, un minimarket (comida), aunque este en UTEC; el lugar no
 * dice que se compro. Va antes que las palabras sueltas y que Claude.
 *
 * Se busca la frase mas larga primero: "uber eats" (comida) gana a "uber" (transporte).
 */
public final class MerchantDirectory {

    /** @param key como aparece normalizado (minusculas, sin tildes); @param kind lo que es, para la descripcion */
    public record Merchant(String key, String name, String kind, ExpenseCategory category) {

        /** "Listo (minimarket)": el nombre y, si el nombre no lo dice, que es. */
        public String display() {
            return kind == null || name.toLowerCase().contains(kind.toLowerCase()) ? name : name + " (" + kind + ")";
        }
    }

    private static Merchant m(String key, String name, String kind, ExpenseCategory category) {
        return new Merchant(key, name, kind, category);
    }

    static final List<Merchant> ALL = List.of(
            // Minimarkets, supermercados y tiendas de conveniencia.
            m("listo", "Listo", "minimarket", ExpenseCategory.FOOD), m("tambo", "Tambo", "minimarket", ExpenseCategory.FOOD),
            m("oxxo", "Oxxo", "minimarket", ExpenseCategory.FOOD), m("mass", "Mass", "minimarket", ExpenseCategory.FOOD),
            m("repshop", "Repshop", "minimarket", ExpenseCategory.FOOD),
            m("plaza vea", "Plaza Vea", "supermercado", ExpenseCategory.FOOD), m("plazavea", "Plaza Vea", "supermercado", ExpenseCategory.FOOD),
            m("tottus", "Tottus", "supermercado", ExpenseCategory.FOOD), m("wong", "Wong", "supermercado", ExpenseCategory.FOOD),
            m("metro", "Metro", "supermercado", ExpenseCategory.FOOD), m("vivanda", "Vivanda", "supermercado", ExpenseCategory.FOOD),
            m("makro", "Makro", "supermercado", ExpenseCategory.FOOD), m("spsa", "Supermercados Peruanos", "supermercado", ExpenseCategory.FOOD),
            m("hipermercados tottus", "Tottus", "supermercado", ExpenseCategory.FOOD),
            // Restaurantes, comida rapida, cafes y delivery.
            m("madam tusan", "Madam Tusan", "restaurante", ExpenseCategory.FOOD), m("tanta", "Tanta", "restaurante", ExpenseCategory.FOOD),
            m("bembos", "Bembos", "hamburguesas", ExpenseCategory.FOOD), m("kfc", "KFC", "comida rápida", ExpenseCategory.FOOD),
            m("mcdonalds", "McDonald's", "comida rápida", ExpenseCategory.FOOD), m("mc donalds", "McDonald's", "comida rápida", ExpenseCategory.FOOD),
            m("burger king", "Burger King", "comida rápida", ExpenseCategory.FOOD), m("popeyes", "Popeyes", "comida rápida", ExpenseCategory.FOOD),
            m("pizza hut", "Pizza Hut", "pizzería", ExpenseCategory.FOOD), m("papa johns", "Papa John's", "pizzería", ExpenseCategory.FOOD),
            m("dominos", "Domino's", "pizzería", ExpenseCategory.FOOD), m("little caesars", "Little Caesars", "pizzería", ExpenseCategory.FOOD),
            m("norkys", "Norky's", "pollería", ExpenseCategory.FOOD), m("rokys", "Roky's", "pollería", ExpenseCategory.FOOD),
            m("pardos chicken", "Pardos Chicken", "pollería", ExpenseCategory.FOOD), m("la lucha", "La Lucha", "sanguchería", ExpenseCategory.FOOD),
            m("chilis", "Chili's", "restaurante", ExpenseCategory.FOOD), m("fridays", "Friday's", "restaurante", ExpenseCategory.FOOD),
            m("starbucks", "Starbucks", "cafetería", ExpenseCategory.FOOD), m("dunkin", "Dunkin'", "cafetería", ExpenseCategory.FOOD),
            m("juan valdez", "Juan Valdez", "cafetería", ExpenseCategory.FOOD), m("san antonio", "San Antonio", "panadería", ExpenseCategory.FOOD),
            m("pinkberry", "Pinkberry", "postres", ExpenseCategory.FOOD), m("china wok", "China Wok", "chifa", ExpenseCategory.FOOD),
            m("uber eats", "Uber Eats", "delivery de comida", ExpenseCategory.FOOD), m("rappi", "Rappi", "delivery", ExpenseCategory.FOOD),
            m("pedidosya", "PedidosYa", "delivery", ExpenseCategory.FOOD), m("pedidos ya", "PedidosYa", "delivery", ExpenseCategory.FOOD),
            m("didi food", "DiDi Food", "delivery de comida", ExpenseCategory.FOOD),
            // Transporte y combustible.
            m("uber", "Uber", "taxi por app", ExpenseCategory.TRANSPORT), m("cabify", "Cabify", "taxi por app", ExpenseCategory.TRANSPORT),
            m("didi", "DiDi", "taxi por app", ExpenseCategory.TRANSPORT), m("indrive", "inDrive", "taxi por app", ExpenseCategory.TRANSPORT),
            m("indriver", "inDrive", "taxi por app", ExpenseCategory.TRANSPORT),
            m("metropolitano", "Metropolitano", "transporte público", ExpenseCategory.TRANSPORT),
            m("linea 1", "Línea 1", "transporte público", ExpenseCategory.TRANSPORT),
            m("primax", "Primax", "grifo", ExpenseCategory.TRANSPORT), m("repsol", "Repsol", "grifo", ExpenseCategory.TRANSPORT),
            m("pecsa", "Pecsa", "grifo", ExpenseCategory.TRANSPORT), m("petroperu", "Petroperú", "grifo", ExpenseCategory.TRANSPORT),
            m("latam", "LATAM", "aerolínea", ExpenseCategory.TRANSPORT), m("sky airline", "Sky Airline", "aerolínea", ExpenseCategory.TRANSPORT),
            m("jetsmart", "JetSMART", "aerolínea", ExpenseCategory.TRANSPORT),
            // Ocio y streaming.
            m("cineplanet", "Cineplanet", "cine", ExpenseCategory.LEISURE), m("cinemark", "Cinemark", "cine", ExpenseCategory.LEISURE),
            m("cinepolis", "Cinépolis", "cine", ExpenseCategory.LEISURE), m("netflix", "Netflix", "streaming", ExpenseCategory.LEISURE),
            m("spotify", "Spotify", "música", ExpenseCategory.LEISURE), m("disney", "Disney+", "streaming", ExpenseCategory.LEISURE),
            m("hbo", "HBO Max", "streaming", ExpenseCategory.LEISURE), m("prime video", "Prime Video", "streaming", ExpenseCategory.LEISURE),
            m("crunchyroll", "Crunchyroll", "streaming", ExpenseCategory.LEISURE), m("steam", "Steam", "videojuegos", ExpenseCategory.LEISURE),
            m("playstation", "PlayStation", "videojuegos", ExpenseCategory.LEISURE), m("xbox", "Xbox", "videojuegos", ExpenseCategory.LEISURE),
            m("nintendo", "Nintendo", "videojuegos", ExpenseCategory.LEISURE), m("blizzard", "Blizzard", "videojuegos", ExpenseCategory.LEISURE),
            m("battle net", "Battle.net", "videojuegos", ExpenseCategory.LEISURE), m("teleticket", "Teleticket", "entradas", ExpenseCategory.LEISURE),
            m("joinnus", "Joinnus", "entradas", ExpenseCategory.LEISURE), m("ticketmaster", "Ticketmaster", "entradas", ExpenseCategory.LEISURE),
            // Salud.
            m("inkafarma", "Inkafarma", "farmacia", ExpenseCategory.HEALTH), m("mifarma", "Mifarma", "farmacia", ExpenseCategory.HEALTH),
            m("boticas peru", "Boticas Perú", "farmacia", ExpenseCategory.HEALTH), m("farmacia universal", "Farmacia Universal", "farmacia", ExpenseCategory.HEALTH),
            m("smart fit", "Smart Fit", "gimnasio", ExpenseCategory.HEALTH), m("smartfit", "Smart Fit", "gimnasio", ExpenseCategory.HEALTH),
            m("bodytech", "Bodytech", "gimnasio", ExpenseCategory.HEALTH), m("sanna", "Sanna", "clínica", ExpenseCategory.HEALTH),
            m("clinica internacional", "Clínica Internacional", "clínica", ExpenseCategory.HEALTH),
            // Servicios.
            m("claro", "Claro", "telefonía", ExpenseCategory.SERVICES), m("movistar", "Movistar", "telefonía", ExpenseCategory.SERVICES),
            m("entel", "Entel", "telefonía", ExpenseCategory.SERVICES), m("bitel", "Bitel", "telefonía", ExpenseCategory.SERVICES),
            m("luz del sur", "Luz del Sur", "luz", ExpenseCategory.SERVICES), m("enel", "Enel", "luz", ExpenseCategory.SERVICES),
            m("sedapal", "Sedapal", "agua", ExpenseCategory.SERVICES), m("calidda", "Cálidda", "gas", ExpenseCategory.SERVICES),
            m("win internet", "WIN Internet", "internet", ExpenseCategory.SERVICES),
            m("google one", "Google One", "almacenamiento en la nube", ExpenseCategory.SERVICES),
            m("icloud", "iCloud", "almacenamiento en la nube", ExpenseCategory.SERVICES),
            // Educacion.
            m("platzi", "Platzi", "cursos", ExpenseCategory.EDUCATION), m("udemy", "Udemy", "cursos", ExpenseCategory.EDUCATION),
            m("coursera", "Coursera", "cursos", ExpenseCategory.EDUCATION), m("crehana", "Crehana", "cursos", ExpenseCategory.EDUCATION),
            m("duolingo", "Duolingo", "idiomas", ExpenseCategory.EDUCATION), m("crisol", "Crisol", "librería", ExpenseCategory.EDUCATION),
            m("tai loy", "Tai Loy", "librería y útiles", ExpenseCategory.EDUCATION),
            // Tiendas por departamento y compras en linea.
            m("ripley", "Ripley", "tienda por departamento", ExpenseCategory.OTHER), m("saga falabella", "Saga Falabella", "tienda por departamento", ExpenseCategory.OTHER),
            m("oechsle", "Oechsle", "tienda por departamento", ExpenseCategory.OTHER), m("sodimac", "Sodimac", "mejoramiento del hogar", ExpenseCategory.OTHER),
            m("promart", "Promart", "mejoramiento del hogar", ExpenseCategory.OTHER), m("mercado libre", "Mercado Libre", "compras en línea", ExpenseCategory.OTHER),
            m("aliexpress", "AliExpress", "compras en línea", ExpenseCategory.OTHER), m("temu", "Temu", "compras en línea", ExpenseCategory.OTHER));

    private static final List<Merchant> LONGEST_FIRST = ALL.stream()
            .sorted(Comparator.comparingInt((Merchant x) -> x.key().length()).reversed()).toList();

    private MerchantDirectory() {
    }

    /** El negocio conocido que aparece en el texto, o vacio. */
    public static Optional<Merchant> find(String text) {
        // El apostrofo se quita (McDonald's -> mcdonalds); el asterisco y el punto separan (DLC*UBER, battle.net).
        String normalized = Texts.normalize(text == null ? "" : text.replace("'", "").replace("’", "").replace('*', ' ').replace('.', ' '));
        if (normalized.isBlank()) return Optional.empty();
        return LONGEST_FIRST.stream().filter(x -> Texts.containsWords(normalized, x.key())).findFirst();
    }
}
