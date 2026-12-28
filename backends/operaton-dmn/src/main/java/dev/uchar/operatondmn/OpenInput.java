package dev.uchar.operatondmn;

import static dev.uchar.operatondmn.Val.Rep.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * The reading of a document that infers nothing from an empty value (RUNTIME-SEMANTICS ch. 1.5). A value or a condition
 * is the record {v, ch, s} of {@link Expressions#effect}, with two more marks in s: "?" where it reads an open value,
 * and "!" with a code where its evaluation faults, so that a part that is read provisionally can drop the fault.
 */
abstract class OpenInput extends Expressions {
    static final String OPEN = "{v: null, ch: [], s: \"?\"}", NOTHING = "{v: null, ch: [], s: null}";

    /** the nodes that can read an open value or fault */
    private static final Set<String> READS = Set.of("AttributeReference", "CharacteristicCheck", "RoleMembership", "RoleBinding", "QuantifierFold", "ParameterReference", "ContextValue");

    /** the nodes of a rule that have this reading here */
    private static final Set<String> CARRIED = Set.of("Rule", "Validity", "PrioritizedDefaults", "Default", "ExceptionGroup", "Consistency", "AttributeReference", "Literal", "ParameterReference", "ContextValue",
            "Binary", "Rounding", "Clamp", "Aggregation", "RoleBinding", "IfThenElse", "Let", "BinderRef", "TextComposition", "LiteralChunk", "EmbeddedExpression", "Compound", "Comparison", "Predicate", "CharacteristicCheck", "RoleMembership",
            "IdentityCheck", "QuantifierFold", "Number", "Text", "Boolean", "Date", "Enumeration", "Unit");

    /** whether the document infers nothing from an empty value */
    final boolean openInput;

    OpenInput(Model model, JsonNode document) {
        super(model);
        openInput = document.has("inferFromEmpty");
        depositing = openInput;
        if (!openInput) return;
        for (String kind : List.of("objectCreations", "factCreations", "allocations", "uniquenesses"))
            if (!document.path("rules").path(kind).isEmpty()) throw DmnCode.INFER_FROM_EMPTY.refuse(kind);
        carried(document.path("rules"));
        for (String t : model.types())
            for (boolean characteristic : new boolean[] {false, true})
                for (JsonNode m : model.members(t, characteristic))
                    if (m.has("timeline") || m.has("cell") || m.has("datatype") && nested(m.get("datatype"))) throw DmnCode.INFER_FROM_EMPTY.refuse("the kind of member of " + Model.name(m));
        for (JsonNode p : model.parameters()) if (p.has("timeline") || nested(p.get("datatype"))) throw DmnCode.INFER_FROM_EMPTY.refuse("the kind of parameter of " + Model.name(p));
    }

    private static void carried(JsonNode n) {
        if (n.has("node") && !CARRIED.contains(node(n)) || n.has("wholePeriod") || node(n).equals("Predicate") && n.path("kind").asText().equals("dayKind")) throw DmnCode.INFER_FROM_EMPTY.refuse(node(n));
        // where a read of the name can stand after an undetermined member, the reading is not defined
        if (node(n).equals("Let") && composed(n.get("body"), fold(n.get("binder")), false)) throw DmnCode.INFER_FROM_EMPTY.refuse("a name in a member of a composite");
        for (JsonNode x : n) carried(x);
    }

    private static String fold(JsonNode name) { return Model.fold(name.asText()); }

    private static boolean composed(JsonNode n, String binder, boolean inside) {
        if (node(n).equals("BinderRef") && fold(n.get("name")).equals(binder)) return inside;
        boolean in = inside || node(n).equals("Compound") && n.get("parts").size() > 1 || node(n).equals("QuantifierFold");
        for (JsonNode x : n) if (composed(x, binder, in)) return true;
        return false;
    }

    @Override
    boolean needs(JsonNode n, Env env) { return super.needs(n, env) || openInput && holds(n, READS); }

    @Override
    Val effect(JsonNode node, Env env) {
        if (!openInput || !needs(node, env)) return super.effect(node, env);
        switch (node(node)) {
            case "AttributeReference": return attribute(node, env);
            case "CharacteristicCheck": return new Val(characteristicState(node, env), BOOL);
            case "RoleMembership": return new Val(membership(node, env), BOOL);
            case "Compound": return new Val(composite(node, env), BOOL);
            case "QuantifierFold": return new Val(quantified(node, env), BOOL);
            case "ParameterReference": {
                String n = lit(Model.name(model.parameter(node.get("parameter").asText())));
                return given(expr(node, env), "get value(given.parameters, " + n + ")", "\"!EF-014 \" + " + n);
            }
            case "ContextValue": return given(expr(node, env), "asOfDate", "\"!EF-011 no evaluation date\"");
            default:
        }
        // one value: where it reads an open one, what it deposited up to there is dropped
        Val x = super.effect(node, env);
        String w = var("w"), code = bind(w, x.code(), "if " + w + ".s = \"?\" then " + OPEN + " else " + w);
        if (node(node).equals("Aggregation") && ranged(node)) code = unlessOpen(rangeOpen(node, env), code);
        return x.as(code);
    }

    private static String unlessOpen(String open, String code) { return open.equals("false") ? code : "(if " + open + " then " + OPEN + " else " + code + ")"; }

    private static Val given(Val x, String present, String fault) {
        return x.as("(if " + present + " = null then {v: null, ch: [], s: " + fault + "} else {v: " + x.code() + ", ch: [], s: null})");
    }

    // ---- roles
    private static String says(String label, String list, Iterable<String> names) {
        List<String> folded = new ArrayList<>();
        for (String n : names) folded.add(Model.fold(n));
        return "f_says(" + label + ", " + lit(list) + ", " + list(folded) + ")";
    }

    /** whether the role `far` of an object is open, given the links it has there; no creation writes one here */
    private static String roleOpen(String label, JsonNode fact, JsonNode far, String links) {
        if (fact.path("reciprocal").asBoolean() || far.path("complete").asBoolean()) return "false";
        return far.path("many").asBoolean() ? "not(" + says(label, "rolesClosed", Model.names(far)) + ")" : "(count(" + links + ") = 0 and not(" + says(label, "rolesEmpty", Model.names(far)) + "))";
    }

    private String roleOpen(String label, JsonNode binding) {
        JsonNode fact = model.fact(binding.get("factType").asText());
        for (JsonNode r : fact.get("roles")) if (Model.same(Model.name(r), binding.get("role").asText())) return roleOpen(label, fact, r, roleLinks(binding, label));
        throw DmnCode.UNKNOWN_NAME.refuse("role " + binding.get("role").asText());
    }

    /** whether a relation along the range of a fold is open on an object that the walk reaches */
    private String rangeOpen(JsonNode node, Env env) {
        List<JsonNode> steps = steps(node);
        String start = node.has("anchor") ? env.form() : env.elem(), reached = roleLinks(steps.get(0), start);
        List<String> open = new ArrayList<>(List.of(roleOpen(start, steps.get(0))));
        for (JsonNode b : steps.subList(1, steps.size())) {
            String e = var("e");
            crossed.put(e, crossed(reached));
            String here = roleOpen(e, b);
            open.add(here.equals("false") ? here : "count((for " + e + " in " + reached + " return " + here + ")[item = true]) > 0");
            reached = "flatten(for " + e + " in " + reached + " return " + roleLinks(b, e) + ")";
        }
        open.removeIf("false"::equals);
        return open.isEmpty() ? "false" : "(" + String.join(" or ", open) + ")";
    }

    /** the record that `end` gives for the object at the end of a path of to-one roles; an open role on the way breaks the read off */
    private String walk(List<JsonNode> steps, String label, String type, BiFunction<String, String, String> end, String absent) {
        if (steps.isEmpty()) return end.apply(label, type);
        String[] h = hop(steps.get(0), label);
        String l = var("l"), e = var("e");
        crossed.put(e, crossed(h[0]));
        return bind(l, h[0], "if count(" + l + ") = 0 then " + unlessOpen(roleOpen(label, steps.get(0)), absent) + " else " + bind(e, l + "[1]", walk(steps.subList(1, steps.size()), e, h[1], end, absent)));
    }

    // ---- members
    private Val attribute(JsonNode node, Env env) {
        known(node, "attribute", "subjectType", "anchor", "path");
        Model.Key key = model.key(node.get("subjectType").asText(), node.get("attribute").asText(), false);
        JsonNode decl = model.member(key), dt = decl.get("datatype");
        List<JsonNode> steps = new ArrayList<>();
        node.path("path").forEach(steps::add);
        String code = walk(steps, node.has("anchor") ? env.form() : env.elem(), node.has("anchor") ? env.formType() : env.elemType(), (label, type) -> {
            if (!model.chain(type).contains(model.type(node.get("subjectType").asText()))) throw DmnCode.READ_BESIDE_SUBJECT.refuse(key.name() + " on " + type);
            Attr m = new Attr(label, key, decl);
            String x = var("x");
            if (derived.contains(key)) return bind(x, row(key, label), "{v: " + raw(x + ".w", rep(dt)) + ", ch: [], s: if " + x + ".o = true then \"?\" else null}");
            return bind(x, givenValue(m), "{v: " + x + ", ch: [], s: if " + x + " != null or " + settled(m) + " then null else \"?\"}");
        }, NOTHING);
        return new Val(code, rep(dt), Units.of(dt), dt);
    }

    /** whether it stands that an input member without a value has none */
    String settled(Attr m) {
        return m.decl().path("complete").asBoolean() ? "true" : says(m.label(), m.key().characteristic() ? "characteristicsAbsent" : "attributesEmpty", List.of(m.key().name()));
    }

    private String characteristicState(JsonNode node, Env env) {
        List<JsonNode> steps = node.has("navigation") ? List.of(node.get("navigation")) : List.of();
        boolean negated = node.path("negated").asBoolean();
        // over an absent link a check is false, negated or not
        return walk(steps, node.has("anchor") ? env.form() : env.elem(), node.has("anchor") ? env.formType() : env.elemType(), (label, type) -> {
            ObjectNode own = node.deepCopy();
            own.remove(List.of("navigation", "anchor"));
            Check c = check(own, env.element(label, type));
            Attr m = c.member();
            String x = var("x"), holds = negated ? "not(" + x + ".w)" : x + ".w", state = derived.contains(m.key()) ? row(m.key(), label)
                    : bind(x, "f_has(" + label + ", " + lit(m.key().name()) + ") = true", "{w: " + x + ", o: not(" + x + " or " + settled(m) + ")}");
            String code = bind(x, state, "if " + x + ".o = true then " + OPEN + " else {v: " + holds + ", ch: [], s: null}");
            return c.narrow() == null ? code : "(if " + c.narrow() + " = true then " + code + " else {v: " + negated + ", ch: [], s: null})";
        }, "{v: false, ch: [], s: null}");
    }

    private String membership(JsonNode node, Env env) {
        known(node, "factType", "role", "negated", "counterpartType");
        JsonNode fact = model.fact(node.get("factType").asText()), roles = fact.get("roles");
        JsonNode far = Model.same(Model.name(roles.get(0)), node.get("role").asText()) ? roles.get(roles.size() - 1) : roles.get(0);
        String links = links(fact, Model.name(far), env.elem()), l = var("l");
        boolean negated = node.path("negated").asBoolean();
        return bind(l, links, "if count(" + l + (node.has("counterpartType") ? "[f_is(item, " + typeList(node.get("counterpartType").asText()) + ")]" : "") + ") > 0 then {v: " + !negated + ", ch: [], s: null} else "
                + unlessOpen(roleOpen(env.elem(), fact, far, l), "{v: " + negated + ", ch: [], s: null}"));
    }

    // ---- Kleene's strong table over n members, h established true and f established false
    private static String holds(JsonNode node, String t, String n) {
        String h = t + ".h", f = t + ".f", k = node.path("threshold").asText();
        return switch (node.get("quantifier").asText()) {
            case "all", "the" -> h + " = " + n;
            case "none" -> f + " = " + n;
            case "atLeast" -> h + " >= " + k;
            case "atMost" -> f + " >= " + n + " - " + k;
            case "exactly" -> "(" + h + " >= " + k + " and " + f + " >= " + n + " - " + k + ")";
            default -> throw DmnCode.CONDITION.refuse("quantifier " + node.get("quantifier").asText());
        };
    }

    private static String fails(JsonNode node, String t, String n) {
        String h = t + ".h", f = t + ".f", k = node.path("threshold").asText();
        return switch (node.get("quantifier").asText()) {
            case "all", "the" -> f + " >= 1";
            case "none" -> h + " >= 1";
            case "atLeast" -> f + " >= " + n + " - " + k + " + 1";
            case "atMost" -> h + " >= " + k + " + 1";
            case "exactly" -> "(" + h + " >= " + k + " + 1 or " + f + " >= " + n + " - " + k + " + 1)";
            default -> throw DmnCode.CONDITION.refuse("quantifier " + node.get("quantifier").asText());
        };
    }

    private String composite(JsonNode node, Env env) {
        known(node, "quantifier", "threshold", "parts");
        String t = var("t");
        return bind(t, "{h: 0, f: 0, u: false, ch: [], s: null}", part(node, env, 0, t));
    }

    /** the members from the i-th on: read until the judgement stands, provisionally after an undetermined one (f_tally) */
    private String part(JsonNode node, Env env, int i, String t) {
        String n = String.valueOf(node.get("parts").size()), ends = "if " + t + ".s != null then {v: null, ch: " + t + ".ch, s: " + t + ".s} else if " + holds(node, t, n) + " then {v: true, ch: " + t + ".ch, s: null} else if "
                + fails(node, t, n) + " then {v: false, ch: " + t + ".ch, s: null} else ";
        if (i == node.get("parts").size()) return ends + "{v: null, ch: " + t + ".ch, s: \"?\"}";
        String p = var("p"), next = var("t");
        return ends + bind(p, effect(node.get("parts").get(i), env).code(), bind(next, "f_tally(" + t + ", " + p + ", " + p + ".v)", part(node, env, i + 1, next)));
    }

    private String quantified(JsonNode node, Env env) {
        known(node, "quantifier", "threshold", "elementType", "anchor", "filter", "test", "sourceRole", "sourcePath");
        if (!ranged(node)) throw DmnCode.FOLD.refuse("a quantifier without a role");
        String q = node.get("quantifier").asText(), k = node.path("threshold").asText();
        boolean implication = q.equals("all") || q.equals("the");
        Range r = range(node, env, true, null);
        Env inner = env.element(r.element(), r.type());
        String e = r.element(), all = var("a"), open = var("b"), some = var("c"), i = var("i"), t = var("t"), p = var("p"), x = var("x"), end = var("t"), fault = var("s");
        String filters = "for " + e + " in " + r.labels() + " return " + (node.has("filter") ? bind(x, effect(node.get("filter"), inner).code(), "{e: " + e + ", v: " + x + ".v, ch: " + x + ".ch, s: " + x + ".s}") : "{e: " + e + ", v: true, ch: [], s: null}");
        // in an open range more members can join, so only what no further member can undo stands
        String n = "count(" + all + ")", holdsOpen = q.equals("atLeast") ? t + ".h >= " + k : "false",
                failsOpen = implication ? t + ".f >= 1" : q.equals("none") ? t + ".h >= 1" : q.equals("atLeast") ? "false" : t + ".h >= " + k + " + 1";
        String holds = "(if " + open + " then " + holdsOpen + " else " + holds(node, t, n) + ")", fails = "(if " + open + " then " + failsOpen + " else " + fails(node, t, n) + ")";
        String excluded = "count(" + all + "[item.v = false])", start = "{h: " + (implication ? excluded : "0") + ", f: " + (implication ? "0" : excluded) + ", u: " + open + " or count(" + all + "[item.s = \"?\"]) > 0, ch: [], s: null}";
        // a member holds or fails for the fold where its filter and its test say so together
        String truth = "if " + some + "[" + i + "].v = true then " + p + ".v else if " + p + ".v = " + implication + " then " + implication + " else null";
        String step = "(for " + t + " in [if " + i + " = 1 then " + start + " else partial[-1]] return if " + t + ".s != null or " + holds + " or " + fails + " then " + t + " else "
                + bind(e, some + "[" + i + "].e", bind(p, effect(node.get("test"), inner).code(), "f_tally(" + t + ", " + p + ", " + truth + ")")) + ")[1]";
        String deposits = "concatenate(flatten(" + all + ".ch), " + t + ".ch)";
        String outcome = "if " + t + ".s != null then {v: null, ch: " + deposits + ", s: " + t + ".s} else if " + holds + " then {v: true, ch: " + deposits + ", s: null} else if " + fails + " then {v: false, ch: " + deposits
                + ", s: null} else {v: null, ch: if " + open + " then [] else " + deposits + ", s: \"?\"}";
        return bind(open, rangeOpen(node, env), bind(all, filters, bind(fault, all + "[f_fault(item.s)][1].s", "if " + fault + " != null then {v: null, ch: [], s: " + fault + "} else "
                + bind(some, all + "[item.s != null or item.v = true]", bind(end, "if count(" + some + ") = 0 then [" + start + "] else for " + i + " in 1..count(" + some + ") return " + step, bind(t, end + "[-1]", outcome))))));
    }
}
