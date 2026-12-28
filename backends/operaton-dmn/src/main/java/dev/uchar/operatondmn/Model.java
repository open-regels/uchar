package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The declarations of a document. A name is matched without regard to the case of A–Z (IR-SPEC ch. 2.1). */
final class Model {
    /** a member by its declaring type; an attribute and a characteristic may share a name */
    record Key(String type, String name, boolean characteristic) {}

    private final Map<String, JsonNode> types = new LinkedHashMap<>();
    private final Map<String, JsonNode> facts = new LinkedHashMap<>();
    private final Map<String, JsonNode> parameters = new LinkedHashMap<>();

    private final Map<String, JsonNode> dayKinds = new LinkedHashMap<>();
    private final JsonNode declaredDayKinds;

    Model(JsonNode model, JsonNode rules) {
        declaredDayKinds = model.path("dayKinds");
        for (JsonNode d : rules.path("dayKindDefinitions")) dayKinds.put(fold(d.get("dayKind").asText()), d);
        for (JsonNode t : model.path("objectTypes")) types.put(fold(name(t)), t);
        for (JsonNode f : model.path("factTypes")) facts.put(fold(name(f)), f);
        for (JsonNode p : model.path("parameters")) parameters.put(fold(name(p)), p);
    }

    static String name(JsonNode n) { return n.get("name").asText(); }

    /** a name as names are compared: without regard to case, and with every run of white space as one space */
    static String fold(String s) {
        StringBuilder b = new StringBuilder(s.replaceAll("[ \\t]+", " ").replaceAll("^ | $", ""));
        for (int i = 0; i < b.length(); i++) if (b.charAt(i) >= 'A' && b.charAt(i) <= 'Z') b.setCharAt(i, (char) (b.charAt(i) + 32));
        return b.toString();
    }

    static boolean same(String a, String b) { return fold(a).equals(fold(b)); }

    private static JsonNode find(Map<String, JsonNode> in, String what, String name) {
        JsonNode n = in.get(fold(name));
        if (n == null) throw DmnCode.UNKNOWN_NAME.refuse(what + " " + name);
        return n;
    }

    JsonNode parameter(String name) { return find(parameters, "parameter", name); }

    /** the name of the day kind that a unit spells, by its name or its plural; null where none does (IR-SPEC ch. 2.9) */
    String dayKindOf(String spelling) {
        for (JsonNode k : declaredDayKinds)
            if (same(name(k), spelling.trim()) || same(k.path("plural").asText(""), spelling.trim())) return name(k);
        return null;
    }

    /** the condition that defines a day kind */
    JsonNode dayKind(String name) { return find(dayKinds, "day kind", name).get("condition"); }

    JsonNode fact(String name) { return find(facts, "fact type", name); }

    Iterable<JsonNode> facts() { return facts.values(); }

    Iterable<JsonNode> parameters() { return parameters.values(); }

    /** the declared spelling of an object type */
    String type(String name) { return name(find(types, "object type", name)); }

    List<String> types() { return types.values().stream().map(Model::name).toList(); }

    /** the type and its supertypes, the nearest first */
    List<String> chain(String type) {
        List<String> out = new ArrayList<>();
        for (String t = type; t != null; ) {
            JsonNode n = find(types, "object type", t);
            out.add(name(n));
            t = n.hasNonNull("supertype") ? n.get("supertype").asText() : null;
        }
        return out;
    }

    /** the type and its subtypes, in declaration order */
    List<String> below(String type) {
        String t = type(type);
        return types().stream().filter(x -> chain(x).contains(t)).toList();
    }

    Key key(String type, String name, boolean characteristic) {
        for (String d : chain(type))
            for (JsonNode m : members(d, characteristic))
                if (same(name(m), name)) return new Key(d, name(m), characteristic);
        throw DmnCode.UNKNOWN_NAME.refuse((characteristic ? "characteristic " : "attribute ") + type + "." + name);
    }

    JsonNode members(String type, boolean characteristic) {
        return find(types, "object type", type).path(characteristic ? "characteristics" : "attributes");
    }

    JsonNode member(Key k) {
        for (JsonNode m : members(k.type(), k.characteristic()))
            if (name(m).equals(k.name())) {
                if (m.has("dimensions")) throw DmnCode.DIMENSION.refuse(k.type() + "." + k.name());
                return m;
            }
        throw DmnCode.UNKNOWN_NAME.refuse(k.type() + "." + k.name());
    }
}
