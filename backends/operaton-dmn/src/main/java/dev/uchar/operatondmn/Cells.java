package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The cells of dimensioned attributes as attributes of their own (RUNTIME-SEMANTICS ch. 5.8c). Beside the declaration
 * of {@code vondstgewicht} stands one per cell, {@code vondstgewicht[najaar]}, with a field {@code cell} that says where
 * the input has it; a cell that is read or written names that attribute, and a fold over dimensions lists the cells it
 * selects, in their order, and is marked {@code cells}.
 */
final class Cells {
    private Cells() {}

    static JsonNode expand(JsonNode document) {
        JsonNode model = document.path("model");
        if (model.findValue("dimensions") == null || model.path("dimensions").isEmpty()) return document;
        ObjectNode out = document.deepCopy();
        Map<String, List<String>> labels = new HashMap<>();
        for (JsonNode d : model.get("dimensions")) labels.put(Model.fold(Model.name(d)), Expressions.texts(d.get("labels")));
        for (JsonNode t : out.get("model").get("objectTypes")) {
            if (!t.has("attributes")) continue;
            ArrayNode attributes = (ArrayNode) t.get("attributes");
            Set<String> names = new HashSet<>();
            for (JsonNode a : attributes) names.add(Model.fold(Model.name(a)));
            for (JsonNode a : List.copyOf(elements(attributes))) {
                if (!a.has("dimensions")) continue;
                List<List<String>> of = new ArrayList<>();
                for (JsonNode d : a.get("dimensions")) {
                    List<String> ls = labels.get(Model.fold(d.asText()));
                    if (ls == null) throw DmnCode.UNKNOWN_NAME.refuse("dimension " + d.asText());
                    // the name of a cell has to tell its labels apart
                    if (a.get("dimensions").size() > 1 && ls.stream().anyMatch(l -> l.contains(", "))) throw DmnCode.DIMENSION.refuse("a label with a comma, of " + d.asText());
                    of.add(ls);
                }
                for (List<String> tuple : product(of)) {
                    ObjectNode cell = a.deepCopy();
                    cell.remove("dimensions");
                    cell.put("name", name(Model.name(a), tuple));
                    if (!names.add(Model.fold(Model.name(cell)))) throw DmnCode.DIMENSION.refuse("a second attribute " + Model.name(cell));
                    ObjectNode at = cell.putObject("cell").put("attribute", Model.name(a));
                    ArrayNode ls = at.putArray("labels");
                    tuple.forEach(ls::add);
                    attributes.add(cell);
                }
            }
        }
        out.set("rules", rewrite(out.get("rules")));
        return out;
    }

    private static List<JsonNode> elements(JsonNode array) {
        List<JsonNode> out = new ArrayList<>();
        array.forEach(out::add);
        return out;
    }

    private static String name(String attribute, List<String> labels) { return attribute + "[" + String.join(", ", labels) + "]"; }

    /** every tuple, the first list outermost */
    private static List<List<String>> product(List<List<String>> lists) {
        List<List<String>> out = List.of(List.of());
        for (List<String> l : lists) {
            List<List<String>> next = new ArrayList<>();
            for (List<String> head : out)
                for (String x : l) {
                    List<String> tuple = new ArrayList<>(head);
                    tuple.add(x);
                    next.add(tuple);
                }
            out = next;
        }
        return out;
    }

    private static JsonNode cell(JsonNode reference, List<String> labels) {
        if (!Expressions.node(reference).equals("AttributeReference")) throw DmnCode.DIMENSION.refuse("a cell of " + Expressions.node(reference));
        return ((ObjectNode) reference.deepCopy()).put("attribute", name(reference.get("attribute").asText(), labels));
    }

    private static JsonNode rewrite(JsonNode n) {
        if (n.isArray()) {
            ArrayNode a = (ArrayNode) n;
            for (int i = 0; i < a.size(); i++) a.set(i, rewrite(a.get(i)));
            return a;
        }
        if (!n.isObject()) return n;
        ObjectNode o = (ObjectNode) n;
        if (o.path("node").asText().equals("DimensionCellRead")) {
            Expressions.known(o, "attribute", "labels");
            return cell(rewrite(o.get("attribute")), Expressions.texts(o.get("labels")));
        }
        for (String k : elementsOf(o)) o.set(k, rewrite(o.get(k)));
        if (o.has("member") && o.has("labels")) o.put("member", name(o.get("member").asText(), Expressions.texts(o.remove("labels"))));
        if (o.has("dimensionSelections")) {
            if (o.has("sourceRole") || o.has("sourcePath") || o.has("filter") || o.get("arguments").size() != 1) throw DmnCode.DIMENSION.refuse("a fold over cells and objects at once");
            List<List<String>> selected = new ArrayList<>();
            for (JsonNode s : o.remove("dimensionSelections")) selected.add(Expressions.texts(s.get("labels")));
            JsonNode of = o.get("arguments").get(0);
            ArrayNode cells = o.putArray("arguments");
            for (List<String> tuple : product(selected)) cells.add(cell(of, tuple));
            o.put("cells", true);
        }
        return o;
    }

    private static List<String> elementsOf(ObjectNode o) {
        List<String> keys = new ArrayList<>();
        o.fieldNames().forEachRemaining(keys::add);
        return keys;
    }
}
