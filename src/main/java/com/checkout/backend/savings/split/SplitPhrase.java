package com.checkout.backend.savings.split;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lee de una frase con quienes se dividio: "cena 120 entre 4 con Ana y Luis" da 4
 * personas y los nombres Ana y Luis. El parser de movimientos ya marca NOT_SPLIT;
 * esto solo sugiere como llenar "Dividir", el usuario lo revisa antes de guardar.
 */
public final class SplitPhrase {

    private static final Map<String, Integer> WORDS = Map.of("dos", 2, "tres", 3, "cuatro", 4, "cinco", 5,
            "seis", 6, "siete", 7, "ocho", 8, "nueve", 9, "diez", 10);
    private static final Pattern COUNT = Pattern.compile("\\bentre\\s+(\\d{1,2}|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern HALF = Pattern.compile("\\ba\\s+medias\\b", Pattern.CASE_INSENSITIVE);
    /** "con Ana, Luis y Pedro": hasta el final o hasta un numero o una palabra de fecha. */
    private static final Pattern WITH = Pattern.compile("\\bcon\\s+([\\p{L} ,]+?)(?=\\s+(?:entre|ayer|hoy|anoche|el|la|por|en|a)\\b|\\s*\\d|$)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LIST_SPLIT = Pattern.compile("\\s*,\\s*|\\s+y\\s+|\\s+e\\s+", Pattern.CASE_INSENSITIVE);
    /** "con los del curso", "con mi mama": no son nombres para una lista. */
    private static final Pattern NOT_A_NAME = Pattern.compile("^(?:los|las|el|la|mi|mis|tu|tus|un|una|unos|unas|todos|todas|amigos?|amigas?|familia)\\b",
            Pattern.CASE_INSENSITIVE);

    private SplitPhrase() {
    }

    /** @param people cuantas personas en total, contandome; null si la frase no lo dice */
    public record Hint(Integer people, List<String> names) {
    }

    public static Hint read(String text) {
        if (text == null || text.isBlank() || text.length() > 300) {
            return new Hint(null, List.of());
        }
        Integer people = null;
        Matcher count = COUNT.matcher(text);
        if (count.find()) {
            String raw = count.group(1).toLowerCase(Locale.ROOT);
            people = WORDS.containsKey(raw) ? WORDS.get(raw) : Integer.valueOf(raw);
        } else if (HALF.matcher(text).find()) {
            people = 2;
        }
        if (people != null && (people < 2 || people > SplitService.MAX_PEOPLE + 1)) {
            people = null;
        }
        List<String> names = new ArrayList<>();
        Matcher with = WITH.matcher(text);
        if (with.find()) {
            for (String piece : LIST_SPLIT.split(with.group(1).strip())) {
                String name = piece.strip();
                if (name.isEmpty() || name.length() > 60 || NOT_A_NAME.matcher(name).find() || names.size() >= SplitService.MAX_PEOPLE) {
                    continue;
                }
                names.add(Character.toUpperCase(name.charAt(0)) + name.substring(1));
            }
        }
        return new Hint(people, names);
    }
}
