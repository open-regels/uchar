package dev.uchar.alefsmi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The names of an ALEF model as uchar's RegelSpraak can read them. An object type is capitalised. A name with a word
 * that is a keyword, or with a capital behind its first word, is joined with hyphens; {@link #restore} puts the name of ALEF back in the IR,
 * where a name is free text.
 */
final class Names {
    private static final Set<String> KEYWORDS = Set.of("is", "zijn", "heeft", "hebben", "moet", "moeten", "voldoet", "voldoen", "gelijk", "ongelijk", "groter", "kleiner", "later",
            "eerder", "leeg", "gevuld", "gevuurd", "uniek", "aan", "plus", "min", "maal", "rekenkundig", "decimalen", "cijfers", "alle", "al", "meerdere", "precies", "getal", "negatief",
            "positief", "kenmerk", "vanaf", "uit", "en", "er", "dat", "die", "elke", "als", "een", "waar", "onwaar", "hele", "hij", "zelf", "indien", "altijd", "recursief", "ongeordend",
            "consistent", "inconsistent", "regelversie", "t/m");
    /** words that open a function ("het aantal …") */
    private static final Set<String> OPENERS = Set.of("aantal", "totaal", "som", "eerste", "laatste", "maximale", "minimale");

    /** phrases that uchar reads as one sign, wherever they stand in a name */
    private static final Pattern PHRASES = Pattern.compile("(?i)\\b(gedeeld door|verminderd met|verenigd met|afgerond op|naar beneden|naar boven|richting nul|weg van nul|tot de macht|in gelijke delen"
            + "|naar rato van|op volgorde van|wordt (verdeeld over|voldaan|bepaald door)|met eenheid|van( de)? maand|ten minste|ten hoogste|geen van de)\\b");

    /** the names that were joined, with the name in ALEF */
    final Map<String, String> joined = new LinkedHashMap<>();

    /** an attribute, a characteristic or a role: uchar reads a capital there as the name of an object type or a domain */
    String own(String name) {
        String lower = Character.toLowerCase(name.charAt(0)) + name.substring(1), out = member(lower);
        if (!lower.equals(name)) joined.put(out, name);
        return out;
    }

    String member(String name) {
        List<String> words = Arrays.asList(name.trim().split("\\s+"));
        if (words.stream().noneMatch(w -> KEYWORDS.contains(w.toLowerCase())) && !OPENERS.contains(words.get(0).toLowerCase()) && !PHRASES.matcher(String.join(" ", words)).find() && !capitalInside(words)) return name;
        if (words.size() == 1) throw new SmiRefusal("the name '" + name + "' is a keyword of RegelSpraak in uchar");
        return join(name, words);
    }

    /** the name of a fact type, which in uchar ends at the article that opens its first role */
    String factType(String name) {
        List<String> words = Arrays.asList(name.trim().split("\\s+"));
        return words.stream().anyMatch(w -> w.toLowerCase().matches("de|het|één|meerdere")) ? join(name, words) : name;
    }

    private String join(String name, List<String> words) {
        String out = String.join("-", words);
        String other = joined.put(out, name);
        if (other != null && !other.equalsIgnoreCase(name)) throw new SmiRefusal("the names '" + other + "' and '" + name + "' become the same");
        return out;
    }

    /** "opmerking NL": in a declaration uchar reads the capitalised word as the name of a domain */
    private static boolean capitalInside(List<String> words) {
        return Character.isLowerCase(words.get(0).charAt(0)) && words.stream().anyMatch(w -> Character.isUpperCase(w.charAt(0)));
    }

    static String type(String name) { return capital(name); }

    static String capital(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    /** every text of an IR document that is a joined name becomes the name in ALEF again; source snippets stay */
    static void restore(JsonNode node, Map<String, String> joined) {
        if (node instanceof ObjectNode o)
            for (Map.Entry<String, JsonNode> e : o.properties()) {
                String name = e.getValue().isTextual() ? joined.get(e.getValue().asText()) : null;
                if (name != null) e.setValue(TextNode.valueOf(name));
            }
        for (JsonNode x : node) restore(x, joined);
    }
}
