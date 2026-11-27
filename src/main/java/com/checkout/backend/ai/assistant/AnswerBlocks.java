package com.checkout.backend.ai.assistant;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Los bloques visuales de una respuesta, en el orden en que Claude los pidio.
 *
 * Cada bloque recibe un id ("b1", "b2"...). Claude escribe "[[b1]]" en su
 * texto final donde quiere que aparezca; asi el orden no depende de como
 * llegue el texto intermedio entre herramientas (en Sonnet 5.5 puede llegar
 * como notas internas y no como texto visible).
 */
public final class AnswerBlocks {

    /** Tope de seguridad: el criterio de "solo lo que haga falta" va en el prompt. */
    public static final int MAX_VISUAL_BLOCKS = 6;
    private static final Pattern MARKER = Pattern.compile("\\[\\[(b\\d{1,2})]]");

    private final Map<String, Map<String, Object>> visual = new LinkedHashMap<>();

    /** Guarda un bloque y devuelve su id; falla si ya se llego al tope. */
    public String add(String kind, Map<String, Object> payload) {
        if (visual.size() >= MAX_VISUAL_BLOCKS) {
            throw new IllegalArgumentException("Ya hay " + MAX_VISUAL_BLOCKS + " bloques visuales: es el maximo. "
                    + "Explica lo demas con texto.");
        }
        String id = "b" + (visual.size() + 1);
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("kind", kind);
        block.put("id", id);
        block.putAll(payload);
        visual.put(id, block);
        return id;
    }

    public int size() {
        return visual.size();
    }

    /**
     * Arma la respuesta: el texto cortado en las marcas, con cada bloque en su
     * lugar. Un bloque sin marca va al final; una marca sin bloque se borra.
     */
    public List<Map<String, Object>> compose(String text) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        Map<String, Map<String, Object>> pending = new LinkedHashMap<>(visual);
        Matcher marker = MARKER.matcher(text == null ? "" : text);
        int cursor = 0;
        while (marker.find()) {
            addText(blocks, text.substring(cursor, marker.start()));
            Map<String, Object> block = pending.remove(marker.group(1));
            if (block != null) {
                blocks.add(block);
            }
            cursor = marker.end();
        }
        addText(blocks, text == null ? "" : text.substring(cursor));
        blocks.addAll(pending.values());
        return blocks;
    }

    /** El texto sin marcas: para WhatsApp y para el historial de la conversacion. */
    public static String plain(String text) {
        return text == null ? "" : MARKER.matcher(text).replaceAll("").replaceAll("\\n{3,}", "\n\n").strip();
    }

    private static void addText(List<Map<String, Object>> blocks, String text) {
        String clean = text.replaceAll("\\n{3,}", "\n\n").strip();
        if (!clean.isEmpty()) {
            Map<String, Object> block = new LinkedHashMap<>();
            block.put("kind", "text");
            block.put("markdown", clean);
            blocks.add(block);
        }
    }

}
