package dev.uchar.operatondmn;

import static dev.uchar.operatondmn.Val.Rep.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The lowering of a document: one decision per derived member, fact type, creation, allocation and consistency rule. */
final class Lowering extends OpenInput {
    /** one writer of a member: the subject type it is written on, its name and the parts of a default or rule version */
    private record Writer(String type, String name, JsonNode annotations, JsonNode condition, JsonNode value, boolean initialisation, JsonNode exceptions, JsonNode validity) {}

    private static final class Writers {
        final List<Writer> rules = new ArrayList<>();
        final List<JsonNode> groups = new ArrayList<>();
        final List<Share> shares = new ArrayList<>();
        final Set<JsonNode> forms = new LinkedHashSet<>();
    }

    /** what an allocation writes on the objects of a type: the shares of its recipients (side q) or the rest of its source (side p) */
    private record Share(String allocation, String type, String side) {}

    /** the effective stack of one concrete type (ch. 7.8, 7.10) */
    private record Stack(List<JsonNode> unordered, List<Writer> ordered, List<Writer> initialisations) {}

    record Decision(String id, String name, Object key, List<String> requires, String body, Collection<JsonNode> forms) {}

    private final JsonNode rules;
    private final Map<Model.Key, Writers> targets = new LinkedHashMap<>();
    private final List<Decision> decisions = new ArrayList<>();
    private final Set<Object> done = new HashSet<>();
    /** the keys whose reads are not all lowered yet, in the order in which they were met */
    private final List<Object> open = new ArrayList<>();
    private final Map<Object, Body> bodies = new HashMap<>();
    /** the decision of the depths per chain of objects, with the fact type that lays it */
    private final Map<String, String> chains = new LinkedHashMap<>();

    private int generations;

    private record Body(String code, String name, Collection<JsonNode> forms, Set<Object> needs, Map<Object, List<Set<String>>> walks) {}

    Lowering(JsonNode document) {
        super(new Model(document.path("model"), document.path("rules")), document);
        if (!document.path("format").asText().equals("uchar-ir-v1")) throw DmnCode.DOCUMENT.refuse(document.path("format").asText());
        rules = document.path("rules");
        creations();
        factCreations();
        for (JsonNode r : rules.path("rules")) {
            known(r, "name", "versions", "statuteAnnotations");
            for (JsonNode v : r.get("versions")) {
                known(v, "validity", "target", "value", "condition", "kind", "presentation");
                JsonNode t = v.get("target");
                if (!node(t).equals("AttributeReference") || t.has("path")) throw DmnCode.TARGET_FORM.refuse(node(t) + (t.has("path") ? " with a path" : ""));
                String kind = v.get("kind").asText();
                boolean characteristic = kind.equals("characteristic");
                if (characteristic && !v.get("value").path("value").path("boolean").asBoolean()) throw DmnCode.TARGET_FORM.refuse("a characteristic with a computed value");
                Writers w = writers(t.get("subjectType").asText(), t.get("attribute").asText(), characteristic);
                w.forms.add(r);
                w.rules.add(new Writer(model.type(t.get("subjectType").asText()), Model.name(r), r.path("statuteAnnotations"), v.get("condition"), v.get("value"),
                        kind.equals("initialisation"), null, v.path("validity")));
            }
        }
        for (JsonNode g : rules.path("prioritizedDefaults")) {
            known(g, "name", "subject", "characteristic", "attribute", "defaults", "unordered", "validity");
            boolean characteristic = g.has("characteristic");
            Writers w = writers(g.get("subject").asText(), g.get(characteristic ? "characteristic" : "attribute").asText(), characteristic);
            w.forms.add(g);
            w.groups.add(g);
        }
        JsonNode allocations = rules.path("allocations");
        for (int i = 0; i < allocations.size(); i++)
            for (JsonNode v : allocations.get(i).get("versions")) {
                known(v, "sourceType", "sourceAttribute", "targetType", "targetAttribute", "method", "ratioAttribute", "maximumAttribute", "roundingDecimals", "remainderAttribute", "orderingAttribute",
                        "descending", "condition", "validity", "connectingRole");
                share(i, v, "targetType", "targetAttribute", "q");
                if (v.has("remainderAttribute")) share(i, v, "sourceType", "remainderAttribute", "p");
            }
        derived.addAll(targets.keySet());
    }

    private void creations() {
        JsonNode forms = rules.path("objectCreations");
        for (int i = 0; i < forms.size(); i++) {
            known(forms.get(i), "name", "versions", "statuteAnnotations");
            for (JsonNode v : forms.get(i).get("versions")) {
                known(v, "createdType", "subject", "assignments", "condition", "validity", "connectingRole");
                String created = model.type(v.get("createdType").asText()), subject = model.type(v.get("subject").asText());
                JsonNode fact = null;
                int role = -1;
                if (v.has("connectingRole")) {
                    fact = model.fact(v.get("connectingRole").get("factType").asText());
                    for (int r = 0; r < fact.get("roles").size(); r++) if (Model.same(Model.name(fact.get("roles").get(r)), v.get("connectingRole").get("role").asText())) role = r;
                    if (role < 0) throw DmnCode.UNKNOWN_NAME.refuse("role " + v.get("connectingRole").get("role").asText());
                } else if (!created.equals(subject)) // the one relation between the two types; between one type and itself the roles are not told apart (ch. 5.5)
                    for (JsonNode f : model.facts())
                        for (int r = 0; r < 2 && f.get("roles").size() == 2; r++)
                            if (fills(created, f, r) && fills(subject, f, 1 - r) && f != fact) {
                                if (fact != null) unclear.add(makings.size());
                                fact = f;
                                role = r;
                            }
                if (fact != null && fact.get("roles").size() != 2) throw DmnCode.RECIPROCAL_FACT_TYPE.refuse(Model.name(fact));
                makings.add(new Making(i, makings.size(), v, created, subject, fact, role));
            }
        }
    }

    private void factCreations() {
        JsonNode forms = rules.path("factCreations");
        for (int i = 0; i < forms.size(); i++) {
            known(forms.get(i), "name", "versions", "statuteAnnotations");
            int index = 0;
            for (JsonNode v : forms.get(i).get("versions")) {
                known(v, "factType", "anchorRole", "targetRole", "anchor", "path", "condition", "validity");
                JsonNode fact = model.fact(v.get("factType").asText()), roles = fact.get("roles");
                if (fact.path("reciprocal").asBoolean() || roles.size() != 2) throw DmnCode.RECIPROCAL_FACT_TYPE.refuse(Model.name(fact));
                int role = Model.same(Model.name(roles.get(0)), v.get("anchorRole").asText()) ? 0 : 1;
                if (!Model.same(Model.name(roles.get(role)), v.get("anchorRole").asText()) || !Model.same(Model.name(roles.get(1 - role)), v.get("targetRole").asText()))
                    throw DmnCode.UNKNOWN_NAME.refuse("roles " + v.get("anchorRole").asText() + " and " + v.get("targetRole").asText());
                // an object is made only where the place is free, so there the order of the two creations would count
                for (Making m : makings)
                    if (m.fact() == fact && !roles.get(m.createdRole()).path("many").asBoolean()) throw DmnCode.FACT_CREATION.refuse("in a relation to one made object, " + Model.name(fact));
                linkings.add(new Linking(i, index++, v, model.type(v.get("anchor").asText()), fact, role));
            }
        }
    }

    private boolean fills(String type, JsonNode fact, int role) { return model.chain(type).contains(model.type(fact.get("roles").get(role).get("objectType").asText())); }

    private void share(int allocation, JsonNode version, String type, String attribute, String side) {
        Writers w = writers(version.get(type).asText(), version.get(attribute).asText(), false);
        Share s = new Share("allocation " + allocation, model.type(version.get(type).asText()), side);
        if (!w.shares.contains(s)) w.shares.add(s);
        w.forms.add(rules.get("allocations").get(allocation));
    }

    private static boolean bounded(JsonNode validity) { return validity.has("from") || validity.has("to"); }

    /** the code where the evaluation date falls in the validity window of its form, else the other (ch. 8.2) */
    private static String within(JsonNode validity, String code, String otherwise) {
        if (!bounded(validity)) return code;
        return "(if f_win(" + (validity.has("from") ? lit(validity.get("from").asText()) : "\"\"") + ", " + (validity.has("to") ? lit(validity.get("to").asText()) : "\"~\"") + ") then " + code + " else " + otherwise + ")";
    }

    private Writers writers(String type, String name, boolean characteristic) {
        return targets.computeIfAbsent(model.key(type, name, characteristic), k -> new Writers());
    }

    // ---- fact types: per side the linked objects of every object
    private String factDecision(JsonNode fact) {
        List<String> rows = given(fact);
        for (Making m : makings)
            if (m.fact() == fact) {
                String o = var("o");
                reads.add("creation " + m.form());
                rows.add("(for " + o + " in " + id("creation " + m.form()) + "[item.v = " + m.index() + "] return " + (m.createdRole() == 0 ? "{p: " + o + ".label, q: " + o + ".of}" : "{p: " + o + ".of, q: " + o + ".label}") + ")");
            }
        List<String> checks = new ArrayList<>();
        for (Linking l : linkings)
            if (l.fact() == fact) {
                String o = var("o"), d = "links " + l.form();
                reads.add(d);
                rows.add("(for " + o + " in " + id(d) + "[item.v = " + l.index() + "] return " + (l.anchorRole() == 0 ? "{p: " + o + ".of, q: " + o + ".to}" : "{p: " + o + ".to, q: " + o + ".of}") + ")");
                if (checks.isEmpty())
                    for (int i = 0; i < 2; i++) // a second filler of a to-one role (ch. 5.5)
                        if (!fact.get("roles").get(i).path("many").asBoolean()) checks.add("if (some e1 in get entries(g1." + (i == 0 ? "q" : "p") + ") satisfies count(e1.value) > 1) then assert(null, false, " + lit("EF-017 " + Model.name(fact.get("roles").get(i))) + ") else ");
            }
        return "(for g1 in [f_index(f_before, concatenate(" + String.join(", ", rows) + "))] return " + String.join("", checks) + "g1)[1]";
    }

    /** the links {p, q} of the input, written on either side */
    private List<String> given(JsonNode fact) {
        List<String> rows = new ArrayList<>();
        int n = fact.get("roles").size(); // the one role of a reciprocal relation is on both sides, and a link of it runs both ways
        for (int i = 0; i < 2; i++) {
            JsonNode holder = fact.get("roles").get(i % n), role = fact.get("roles").get((n - 1) * (1 - i));
            String reach = Model.names(role).stream().map(x -> "f_nn(get value(o1.roles, " + lit(x) + "))").collect(Collectors.joining(", ", "concatenate(", ")"));
            rows.add("flatten(for o1 in given.instances[list contains(" + typeList(holder.get("objectType").asText()) + ", item.objectType)] return for t1 in " + reach + " return "
                    + (i == 0 ? "{p: o1.label, q: t1}" : "{p: t1, q: o1.label}") + ")");
        }
        return rows;
    }

    // ---- candidates
    private static String decided(String v) { return "(" + v + ".j = true and (" + v + ".w != null or " + v + ".u = true or " + v + ".x != null))"; }

    /** the first candidate that is justified and has a value, or null; a later one is evaluated only when no earlier one decides */
    private String first(List<String> candidates) {
        String out = "null";
        for (String c : candidates.reversed()) {
            String v = var("v");
            out = "(for " + v + " in [" + c + "] return if " + decided(v) + " then " + v + " else " + out + ")[1]";
        }
        return out;
    }

    /** a value in the unit of the member it is written to */
    private Val assigned(JsonNode value, Env env, JsonNode decl) { return assigned(expr(value, env), decl); }

    private Val assigned(Val x, JsonNode decl) {
        JsonNode dt = decl.get("datatype");
        Val.Rep to = rep(dt);
        if (to != x.rep() && !(x.number() && (to == DEC || to == RAT))) throw DmnCode.ASSIGNMENT.refuse(x.rep() + " to " + Model.name(decl));
        return scale(x, Units.convert(x.unit(), Units.of(dt)));
    }

    /** a fraction in the declared decimals, or null where it does not fit them */
    private static String fit(String fraction, JsonNode datatype) { return "f_fit(" + fraction + ", " + (datatype.path("whole").asBoolean() ? "0" : datatype.get("decimals").asText()) + ")"; }

    /** one writer: j justified, y the exact value, u whether there is one, w the value as its target holds it, ch what it deposits */
    private String candidate(Writer d, Env env, JsonNode decl, boolean characteristic) {
        String asked = "[]";
        depositing = true;
        String head = "{n: " + lit(d.name()) + ", s: " + list(texts(d.annotations())) + ", j: " + within(d.validity(), d.condition() == null ? "true" : gate(d.condition(), env), "false");
        if (d.condition() != null && divides(d.condition())) {
            // on a target over time uchar reads every part of a condition, not up to the one that settles it
            if (decl.has("timeline")) throw DmnCode.DIVISION_IN_CONDITION.refuse("of a time-dependent member, " + Model.name(decl));
            asked = within(d.validity(), conditionDeposit(d.condition(), env), "[]");
        }
        if (characteristic) {
            depositing = false;
            return head + ", w: " + (d.value().isBoolean() ? d.value().asBoolean() : d.value().path("value").path("boolean").asBoolean()) + ", ch: " + asked + "}";
        }
        Val x = assigned(d.value(), env, decl);
        JsonNode dt = decl.get("datatype");
        Val.Rep to = rep(dt);
        Val y = new Val("y", x.rep());
        String w = to == RAT ? rat(y) : to == DEC ? fit(rat(y), dt) : "y";
        String own = divides(d.value()) ? "(if j then " + deposit(d.value(), env) + " else [])" : "[]";
        depositing = false;
        return head + ", y: if j then " + x.code() + " else null, u: y != null, w: if u then " + w + " else null, ch: " + (asked.equals("[]") ? own : "concatenate(" + asked + ", " + own + ")") + "}";
    }

    private static Writer writer(JsonNode d, JsonNode validity, String type, String fallbackName, boolean characteristic) {
        known(d, "name", "decision", "justification", "consequence", "initialisation", "exceptions", "statuteAnnotations");
        String name = d.path("name").asText("");
        return new Writer(type, name.isEmpty() ? fallbackName : name, d.path("statuteAnnotations"), d.get("justification"), d.get(characteristic && !d.path("initialisation").asBoolean() ? "decision" : "consequence"),
                d.path("initialisation").asBoolean(), d.get("exceptions"), validity);
    }

    /** a default with its exceptions, which go before it */
    private String withExceptions(Writer d, Env env, JsonNode decl, boolean characteristic, String path) {
        String own = d.value() == null ? "null" : candidate(d, env, decl, characteristic);
        if (d.exceptions() == null) return own;
        List<String> members = new ArrayList<>();
        for (JsonNode m : d.exceptions().get("members")) {
            List<String> cs = new ArrayList<>();
            for (JsonNode x : m.get("defaults")) cs.add(withExceptions(writer(x, d.validity(), d.type(), "", characteristic), env, decl, characteristic, path + "/" + cs.size()));
            members.add(first(cs));
        }
        return reconcile(members, own, path, decl, characteristic);
    }

    /** the values of candidates as they are compared: a fraction by its one text */
    private static String values(String candidates, JsonNode decl, boolean characteristic) {
        return "distinct values(" + (!characteristic && rep(decl.get("datatype")) == RAT ? "for r1 in " + candidates + ".w return f_rout(r1)" : candidates + ".w") + ")";
    }

    /** declared-unordered members: they agree, or conflict in a fact of the channel under their path (ch. 7.2, 7.9) */
    private String reconcile(List<String> members, String otherwise, String path, JsonNode decl, boolean characteristic) {
        String v = var("v"), conflict = "{n: " + lit(path) + ", s: [], j: true, w: null, x: " + lit(path) + ", ch: [\"EF-027\"]}";
        return "(for " + v + " in [[" + String.join(", ", members) + "][item != null]] return if count(" + v + ") = 0 then " + otherwise + " else if count(" + v + "[item.x != null]) > 0 then " + v
                + "[item.x != null][1] else if count(" + values(v, decl, characteristic) + ") > 1 then " + conflict + " else " + v + "[1])[1]";
    }

    private Stack stack(String type, Writers info, boolean characteristic) {
        List<String> levels = model.chain(type).reversed();
        List<JsonNode> groups = info.groups.stream().filter(g -> levels.contains(model.type(g.get("subject").asText()))).toList();
        List<Writer> own = info.rules.stream().filter(r -> levels.contains(r.type())).toList();
        if (groups.isEmpty()) return null;
        if (groups.size() > 1 && own.isEmpty() && groups.stream().map(g -> model.type(g.get("subject").asText())).distinct().count() == 1) return new Stack(groups, null, List.of());
        List<Writer> exceptions = new ArrayList<>();
        Writer base = null;
        List<Writer> inits = new ArrayList<>(), left = new ArrayList<>(), above = new ArrayList<>(); // an inherited initialisation stays, above an own one
        for (String level : levels) {
            List<JsonNode> here = groups.stream().filter(g -> model.type(g.get("subject").asText()).equals(level)).toList();
            List<Writer> rulesHere = own.stream().filter(r -> r.type().equals(level)).toList();
            if (here.size() > 1) throw DmnCode.DEFAULTS.refuse("unordered groups in a type chain");
            if (rulesHere.size() + here.size() > 1) throw DmnCode.DEFAULTS.refuse("more than one writer on " + level);
            List<Writer> ds = new ArrayList<>(rulesHere);
            for (JsonNode g : here) for (JsonNode d : g.get("defaults")) ds.add(writer(d, g.path("validity"), level, Model.name(g), characteristic));
            for (Writer d : ds) if (d.initialisation()) {
                if (d.exceptions() != null && !inits.isEmpty()) throw DmnCode.DEFAULTS.refuse("an initialisation with exceptions below an inherited one");
                if (d.exceptions() != null) above.add(new Writer(d.type(), d.name(), d.annotations(), d.condition(), null, false, d.exceptions(), d.validity())); // they decide above the input (ch. 7.9)
                inits.add(new Writer(d.type(), d.name(), d.annotations(), d.condition(), d.value(), true, null, d.validity()));
            }
            ds.removeIf(Writer::initialisation);
            if (!ds.isEmpty() && ds.getLast().value() != null) {
                if (base != null && base.exceptions() != null) // what goes before a base that is replaced stays (ch. 7.10)
                    left.addFirst(new Writer(base.type(), base.name(), base.annotations(), base.condition(), null, false, base.exceptions(), base.validity()));
                base = ds.removeLast();
            }
            exceptions.addAll(0, ds);
        }
        exceptions.addAll(left);
        if (base != null) exceptions.add(base);
        exceptions.addAll(above);
        return new Stack(null, exceptions, inits);
    }

    // ---- members
    private String memberDecision(Model.Key key) {
        Writers info = targets.get(key);
        JsonNode decl = model.member(key);
        if (openInput) return openDecision(key, info, decl);
        boolean characteristic = key.characteristic(), temporal = decl.has("timeline");
        start = temporal ? String.valueOf(grid(decl.get("timeline")).start()) : "null";
        Val.Rep rep = characteristic ? BOOL : rep(decl.get("datatype"));
        if (rep == NESTED && (temporal || decl.has("cell"))) throw DmnCode.DATATYPE.refuse(node(decl.get("datatype")) + (temporal ? " over time" : " with dimensions"));
        String place = key.type() + "." + key.name();
        List<String> branches = new ArrayList<>();
        for (String type : model.below(key.type())) {
            String s = var("s"), p = temporal ? var("p") : null, o = var("o");
            Env env = Env.of(s, type, p);
            Attr self = new Attr(s, key, decl);
            Stack stack = stack(type, info, characteristic);
            List<Share> shares = info.shares.stream().filter(x -> model.chain(type).contains(x.type())).toList();
            if (stack != null && !shares.isEmpty()) throw DmnCode.ALLOCATION.refuse("beside a defaults group on " + place);
            if (temporal && info.rules.stream().anyMatch(r -> bounded(r.validity())) || temporal && info.groups.stream().anyMatch(g -> bounded(g.path("validity")))) throw DmnCode.VALIDITY_WINDOW.refuse("of a time-dependent member, " + place);
            List<Writer> all = new ArrayList<>();
            List<String> entries = new ArrayList<>();
            List<Writer> inits = new ArrayList<>();
            boolean several = false;
            if (stack != null && stack.unordered() != null) {
                List<String> groups = new ArrayList<>();
                for (JsonNode g : stack.unordered()) {
                    List<String> cs = new ArrayList<>();
                    String level = model.type(g.get("subject").asText());
                    for (JsonNode x : g.get("defaults")) {
                        Writer d = writer(x, g.path("validity"), level, Model.name(g), characteristic);
                        if (d.initialisation()) throw DmnCode.DEFAULTS.refuse("an initialisation in an unordered group");
                        all.add(d);
                        cs.add(withExceptions(d, env.at(level), decl, characteristic, place + "/" + cs.size()));
                    }
                    groups.add(first(cs));
                }
                entries.add("c: " + reconcile(groups, "null", place, decl, characteristic));
            } else if (stack != null) {
                List<String> cs = new ArrayList<>();
                for (Writer d : stack.ordered()) cs.add(withExceptions(d, env.at(d.type()), decl, characteristic, place + "/" + cs.size()));
                all.addAll(stack.ordered());
                inits.addAll(stack.initialisations());
                entries.add("c: " + first(cs));
            } else {
                List<String> cs = new ArrayList<>();
                List<String> chain = model.chain(type);
                for (Writer d : info.rules) {
                    if (!chain.contains(d.type())) continue;
                    if (d.initialisation()) {
                        if (!inits.isEmpty()) throw DmnCode.DEFAULTS.refuse("two initialisations of " + place);
                        inits.add(d);
                        continue;
                    }
                    all.add(d);
                    cs.add(candidate(d, env.at(d.type()), decl, characteristic));
                }
                several = cs.size() > 1 || !shares.isEmpty(); // an object can receive from more than one source
                String written = "[" + String.join(", ", cs) + "]";
                for (Share x : shares) {
                    reads.add(x.allocation());
                    written = "concatenate(" + written + ", f_nn(get value(" + id(x.allocation()) + "." + x.side() + ", " + s + ")))";
                }
                entries.add("cs: " + written);
                entries.add("ds: cs[" + decided("item") + "]");
                // two rules that write different values are a fault (EF-016)
                entries.add("c: " + (several ? "if count(" + values("ds", decl, characteristic) + ") > 1 then assert(null, false, " + lit("EF-016 " + place) + ") else ds[1]" : "ds[1]"));
            }
            String own = temporal ? given(self) : null;
            entries.add("i: " + (temporal ? characteristic ? "f_at(" + own + ", " + p + ")" : raw("f_at(" + own + ", " + p + ")", rep)
                    : characteristic ? "(if f_has(" + s + ", " + lit(key.name()) + ") = true then true else null)" : givenValue(self)));
            String otherwise = "{n: null, s: [], w: i, ch: []}";
            if (!inits.isEmpty()) {
                all.addAll(inits);
                List<String> cs = new ArrayList<>();
                for (Writer d : inits) cs.add(candidate(d, env.at(d.type()), decl, characteristic));
                entries.add("z: if c = null and i = null then " + (cs.size() == 1 ? cs.get(0) : first(cs)) + " else null");
                otherwise = "if i != null then " + otherwise + " else if z.j != true then {n: null, s: [], w: i, ch: f_nn(z.ch)} else if z.w != null or z.u = true then z else {n: null, s: [], w: null, ch: z.ch}";
            }
            entries.add("g: if c != null then f_keep(c, i) else " + otherwise);
            String w = characteristic ? "(i = true or g.w = true)" : rep == RAT ? "f_rout(g.w)" : rep == DEC ? "(if g.w = null then null else string(g.w))" : "g.w";
            if (characteristic && temporal) w = "(if " + w + " then true else null)";
            // a value that does not fit the declared decimals is a fault (EF-006)
            if (rep == DEC) w = "if g.u = true and g.w = null then assert(null, false, " + lit("EF-006 " + place) + ") else " + w;
            entries.add("w: " + w);
            // outside a defaults group every writer deposits, inside one only the one that decides
            String ch = stack != null ? "f_nn(" + o + ".g.ch)" : "distinct values(concatenate(flatten(" + o + ".cs.ch), f_nn(" + o + ".g.ch)))";
            String row = "(for " + o + " in [{" + String.join(", ", entries) + "}] return {" + (temporal ? "a: " + p : "id: " + s) + ", w: " + o + ".w, x: " + o + ".g.x, ch: " + ch
                    + ", r: " + o + ".g.n, s: f_nn(" + o + ".g.s)})[1]";
            for (Making m : makings) if (m.created().equals(type)) reads.add("creation " + m.form());
            String objects = "f_own[item.objectType = " + lit(type) + "].label";
            if (!temporal) {
                branches.add("for " + s + " in " + objects + " return " + row);
                continue;
            }
            String bounds = given(self, false);
            List<String> cut = new ArrayList<>(List.of(bounds + ".a", bounds + ".b"));
            for (Writer d : all) cutsOf(d, env.at(d.type()).during(null), characteristic, cut);
            String q = var("q"), k = var("k");
            // a characteristic holds in closed periods: a rule that writes an open one is a fault (EF-023)
            branches.add("for " + s + " in " + objects + " return (for " + q + " in [for " + p + " in f_cuts(concatenate(" + String.join(", ", cut) + ")) return " + row + "] return {id: " + s
                    + ", t: " + (characteristic ? "if count([" + q + "[1], " + q + "[-1]][item.w = true and item.r != null]) > 0 then assert([], false, " + lit("EF-023 " + place) + ") else " : "")
                    + "f_runs(" + q + ", f_starts(" + q + ")), x: " + q + "[item.x != null][1].x, ch: distinct values(flatten(" + q + ".ch)), why: for " + k + " in " + q
                    + " return {from: " + k + ".a, r: " + k + ".r, s: " + k + ".s}})[1]");
        }
        return branches.size() == 1 ? branches.get(0) : branches.stream().map(b -> "(" + b + ")").collect(Collectors.joining(", ", "concatenate(", ")"));
    }

    // ---- members of a document that infers nothing from an empty value (ch. 1.5)
    /** a writer or a default: it decides, gives way, or is open, with the constant that is all it can decide where it has one */
    private String outcome(Writer d, Env env, JsonNode decl, boolean characteristic) {
        String c = var("c"), x = var("x"), from = ", n: " + lit(d.name()) + ", s: " + list(texts(d.annotations())) + "}", decides, open = "{k: \"o\", ch: " + c + ".ch}";
        if (characteristic) {
            boolean w = d.value().isBoolean() ? d.value().asBoolean() : d.value().path("value").path("boolean").asBoolean();
            decides = "{k: \"d\", w: " + w + ", ch: " + c + ".ch" + from;
            open = "f_const(" + w + ", " + c + ".ch)";
        } else {
            Val v = effect(d.value(), env);
            String ch = "concatenate(" + c + ".ch, " + x + ".ch)";
            decides = bind(x, v.code(), "if f_fault(" + x + ".s) then {k: \"!\", e: " + x + ".s, ch: []} else if " + x + ".s != null then " + open + " else if " + x + ".v = null then {k: \"a\", ch: " + ch + "} else {k: \"d\", w: "
                    + written(assigned(v.as(x + ".v"), decl), decl) + ", ch: " + ch + from);
            if (node(d.value()).equals("Literal")) open = "f_const(" + written(assigned(d.value(), env, decl), decl) + ", " + c + ".ch)";
        }
        String condition = d.condition() == null ? "{v: true, ch: [], s: null}" : effect(d.condition(), env).code();
        return within(d.validity(), bind(c, condition, "if f_fault(" + c + ".s) then {k: \"!\", e: " + c + ".s, ch: []} else if " + c + ".s != null then " + open + " else if " + c + ".v = true then " + decides + " else {k: \"a\", ch: " + c + ".ch}"), "{k: \"a\", ch: []}");
    }

    /** a value as its target holds it, a fraction as its one text; null where it does not fit the declared decimals */
    private String written(Val x, JsonNode decl) {
        JsonNode dt = decl.get("datatype");
        return rep(dt) == RAT ? "f_rout(" + rat(x) + ")" : rep(dt) == DEC ? fit(rat(x), dt) : x.code();
    }

    /** the places of a default in its chain: its exceptions, and below them its own content */
    private void places(Writer d, Env env, JsonNode decl, boolean characteristic, String path, List<String> out) {
        if (d.exceptions() != null) {
            List<String> members = new ArrayList<>();
            for (JsonNode m : d.exceptions().get("members")) {
                List<String> chain = new ArrayList<>();
                for (int i = 0; i < m.get("defaults").size(); i++) places(writer(m.get("defaults").get(i), d.validity(), d.type(), "", characteristic), env, decl, characteristic, path + "/" + i, chain);
                members.add(read(chain, 0, "null"));
            }
            out.add("f_agree([" + String.join(", ", members) + "], " + lit(path) + ")");
        }
        if (d.value() != null) out.add(outcome(d, env, decl, characteristic));
    }

    /** a chain from high to low, each place read only where the outcome does not stand without it; `above` is the constant of the open ones before it */
    private String read(List<String> places, int i, String above) {
        if (i == places.size()) return above.equals("null") ? "{k: \"a\", ch: []}" : "(if " + above + " = null then {k: \"a\", ch: []} else {k: \"v\", w: " + above + ".w, ch: []})";
        String c = var("c");
        return bind(c, "f_above(" + above + ", " + places.get(i) + ")", "if " + c + ".end != null then " + c + ".end else " + read(places, i + 1, c + ".on"));
    }

    private String openDecision(Model.Key key, Writers info, JsonNode decl) {
        boolean characteristic = key.characteristic();
        String place = key.type() + "." + key.name();
        List<String> branches = new ArrayList<>();
        for (String type : model.below(key.type())) {
            String s = var("s"), o = var("o"), way = "{k: \"a\", ch: []}", g, others = "[]";
            Env env = Env.of(s, type, null);
            Attr self = new Attr(s, key, decl);
            List<String> chain = model.chain(type), entries = new ArrayList<>();
            List<Writer> own = info.rules.stream().filter(r -> chain.contains(r.type())).toList();
            List<JsonNode> groups = info.groups.stream().filter(x -> chain.contains(model.type(x.get("subject").asText()))).toList();
            Stack stack = stack(type, info, characteristic);
            List<Writer> inits = stack != null ? stack.initialisations() : own.stream().filter(Writer::initialisation).toList();
            if (stack == null && inits.size() > 1) throw DmnCode.DEFAULTS.refuse("two initialisations of " + place);
            boolean written = own.stream().anyMatch(r -> !r.initialisation());
            for (JsonNode x : groups) for (JsonNode d : x.get("defaults")) written |= !d.path("initialisation").asBoolean() || d.has("exceptions");
            // an initialisation is at its turn where the input, and every writer above it, stands to give nothing
            List<String> lowest = new ArrayList<>();
            for (Writer d : inits) lowest.add(outcome(d, env.at(d.type()), decl, characteristic));
            String last = inits.isEmpty() ? way : "if i != null then " + way + " else " + read(lowest, 0, "null");
            entries.add("i: " + (characteristic ? "(if f_has(" + s + ", " + lit(key.name()) + ") = true then true else null)" : givenValue(self)));
            if (!written) g = "if i = null and not(" + settled(self) + ") then {k: \"o\", ch: []} else " + last;
            else if (stack != null && stack.unordered() != null) {
                List<String> members = new ArrayList<>();
                for (JsonNode x : stack.unordered()) {
                    List<String> places = new ArrayList<>();
                    String level = model.type(x.get("subject").asText());
                    for (int i = 0; i < x.get("defaults").size(); i++) {
                        Writer d = writer(x.get("defaults").get(i), x.path("validity"), level, Model.name(x), characteristic);
                        if (d.initialisation()) throw DmnCode.DEFAULTS.refuse("an initialisation in an unordered group");
                        places(d, env.at(level), decl, characteristic, place + "/" + i, places);
                    }
                    members.add(read(places, 0, "null"));
                }
                g = "f_agree([" + String.join(", ", members) + "], " + lit(place) + ")";
            } else if (stack != null) {
                List<String> places = new ArrayList<>();
                for (int i = 0; i < stack.ordered().size(); i++) places(stack.ordered().get(i), env.at(stack.ordered().get(i).type()), decl, characteristic, place + "/" + i, places);
                if (!inits.isEmpty()) places.add("(" + last + ")");
                g = read(places, 0, "null");
            } else {
                entries.add("rs: [" + own.stream().filter(r -> !r.initialisation()).map(r -> outcome(r, env.at(r.type()), decl, characteristic)).collect(Collectors.joining(", ")) + "]");
                others = o + ".rs.ch";
                g = "if count(rs[item.k = \"!\"]) > 0 then rs[item.k = \"!\"][1] else if count(distinct values(rs[item.k = \"d\"].w)) > 1 then assert(null, false, " + lit("EF-016 " + place)
                        + ") else if count(rs[item.k = \"d\"]) > 0 then rs[item.k = \"d\"][1] else if count(rs[item.k = \"o\" or item.k = \"v\"]) > 0 then {k: \"o\", ch: []} else " + last;
            }
            entries.add("g: " + g);
            Val.Rep rep = characteristic ? BOOL : rep(decl.get("datatype"));
            String text = rep == DEC ? "string(%s)" : "%s", input = rep == RAT ? "f_rout(i)" : rep == DEC ? "if i = null then null else string(i)" : "i";
            entries.add("w: if g.k = \"!\" then assert(null, false, g.e) else " + (characteristic ? "(i = true or g.k = \"d\" and g.w = true)"
                    : "if g.k = \"d\" then (if g.w = null then assert(null, false, " + lit("EF-006 " + place) + ") else " + String.format(text, "g.w") + ") else if g.k = \"o\" or g.k = \"v\" then null else " + input));
            // open with not attributing, a characteristic stands not to hold: whatever the case adds, nothing attributes it
            entries.add("o: " + (characteristic ? "not(w) and (g.k = \"o\" or g.k = \"v\" and g.w = true)" : "g.k = \"o\" or g.k = \"v\""));
            // outside a defaults group every writer deposits, inside one only what decides
            String deposits = stack != null ? "if " + o + ".g.k = \"d\" or " + o + ".g.k = \"c\" then f_nn(" + o + ".g.ch) else []" : "distinct values(concatenate(flatten(" + others + "), f_nn(" + o + ".g.ch)))";
            branches.add("for " + s + " in f_own[item.objectType = " + lit(type) + "].label return (for " + o + " in [{" + String.join(", ", entries) + "}] return {id: " + s + ", w: " + o + ".w, o: " + o + ".o, x: " + o + ".g.x, ch: " + deposits
                    + ", r: " + o + ".g.n, s: f_nn(" + o + ".g.s)})[1]");
        }
        return branches.size() == 1 ? branches.get(0) : branches.stream().map(b -> "(" + b + ")").collect(Collectors.joining(", ", "concatenate(", ")"));
    }

    private void cutsOf(Writer d, Env env, boolean characteristic, List<String> out) {
        if (d.condition() != null) cuts(d.condition(), env, out);
        if (d.value() != null && d.value().has("node")) cuts(d.value(), env, out);
        if (d.exceptions() != null)
            for (JsonNode m : d.exceptions().get("members"))
                for (JsonNode x : m.get("defaults")) cutsOf(writer(x, d.validity(), d.type(), "", characteristic), env, characteristic, out);
    }

    // ---- allocations (ch. 4)
    /** per recipient (q) and per source (p) the candidates that an allocation writes on them */
    private String allocationDecision(JsonNode form) {
        List<String> rows = new ArrayList<>();
        String head = "n: " + lit(Model.name(form)) + ", s: " + list(texts(form.path("statuteAnnotations")));
        for (JsonNode v : form.get("versions")) {
            String source = model.type(v.get("sourceType").asText()), target = model.type(v.get("targetType").asText()), method = v.get("method").asText();
            boolean ordered = method.equals("ordered");
            String p = var("p"), q = var("q"), a = var("a"), rs = var("r"), al = var("v");
            Val pot = member(p, source, v.get("sourceAttribute").asText());
            JsonNode role = v.get("connectingRole");
            String weight = v.has("ratioAttribute") ? rat(member(q, target, v.get("ratioAttribute").asText())) : "{n: 1, d: 1}", cap = "null", key = "null";
            if (v.has("maximumAttribute")) {
                Val m = member(q, target, v.get("maximumAttribute").asText());
                cap = rat(scale(m, Units.convert(m.unit(), pot.unit())));
            }
            if (ordered) {
                Val k = member(q, target, v.get("orderingAttribute").asText());
                if (k.rep() != DEC && k.rep() != DATE) throw DmnCode.ALLOCATION.refuse("in the order of a value of kind " + k.rep());
                key = k.code();
            }
            String decimals = v.has("roundingDecimals") ? v.get("roundingDecimals").asText() : "null", capped = String.valueOf(v.has("maximumAttribute"));
            String split = ordered ? "f_ordered(" + a + ", " + rs + ", f_order(" + rs + ".k, " + v.path("descending").asBoolean() + "), " + decimals + ", " + capped + ")"
                    : "f_split(" + a + ", " + rs + ", " + decimals + ", " + capped + ")";
            String env = v.has("condition") ? gate(v.get("condition"), Env.of(p, source, null)) : "true";
            String share = var("h"), rest = "[]";
            if (v.has("remainderAttribute")) rest = "[{l: " + p + ", v: " + written(head, al + ".rest", pot, source, v.get("remainderAttribute").asText(), "[]") + "}]";
            rows.add("for " + p + " in " + population(source) + ".label return (for " + a + " in [if " + within(v.path("validity"), env, "false") + " then " + rat(pot)
                    + " else null] return (for " + rs + " in [if " + a + " = null then [] else for " + q + " in " + roleLinks(role, p) + "[f_is(item, " + typeList(target) + ")] return {q: " + q + ", v: " + weight + ", m: "
                    + cap + ", k: " + key + "}] return if count(" + rs + ") = 0 then null else (for " + al + " in [" + split + "] return {q: for " + share + " in " + al + ".sh return {l: " + share + ".q, v: "
                    + written(head, share + ".y", pot, target, v.get("targetAttribute").asText(), share + ".ch") + "}, p: " + rest + "})[1])[1])[1]");
        }
        String all = rows.size() == 1 ? rows.get(0) : "concatenate(" + rows.stream().map(r -> "(" + r + ")").collect(Collectors.joining(", ")) + ")";
        String side = "context(for l1 in distinct values(r1.%1$s.l) return {key: l1, value: r1.%1$s[item.l = l1].v})";
        return "(for r0 in [(" + all + ")[item != null]] return (for r1 in [{q: flatten(r0.q), p: flatten(r0.p)}] return {q: " + String.format(side, "q") + ", p: " + String.format(side, "p") + "})[1])[1]";
    }

    /** an amount in the unit of the pot as a candidate for a member, which checks that it fits */
    private String written(String head, String amount, Val pot, String type, String attribute, String deposits) {
        JsonNode dt = model.member(model.key(type, attribute, false)).get("datatype");
        String y = var("y"), exact = scale(new Val(amount, RAT, pot.unit()), Units.convert(pot.unit(), Units.of(dt))).code();
        String fitted = rep(dt) == RAT ? y : fit(y, dt);
        return "(for " + y + " in [" + exact + "] return {" + head + ", j: true, u: " + y + " != null, w: " + fitted + ", ch: " + deposits + "})[1]";
    }

    // ---- object creations (ch. 5.5)
    /** the objects a creation makes, in the form of an object of the input: a value assigned to a member is its input value */
    private String creationDecision(int form) {
        List<String> rows = new ArrayList<>();
        JsonNode f = rules.get("objectCreations").get(form);
        for (Making m : makings) {
            if (m.form() != form) continue;
            JsonNode v = m.version();
            String s = var("s"), makes = v.has("condition") ? gate(v.get("condition"), Env.of(s, m.subject(), null)) : "true", linked = null;
            if (m.fact() != null && !m.fact().get("roles").get(m.createdRole()).path("many").asBoolean()) { // a link of the input takes the only place
                linked = var("l");
                makes = "(if " + makes + " then get value(" + linked + ", " + s + ") = null else false)";
            }
            if (unclear.contains(m.index())) makes = "(if " + makes + " then assert(false, false, " + lit("EF-018 " + m.subject() + " " + m.created()) + ") else false)";
            Env env = Env.of(s, m.subject(), null);
            List<String> attributes = new ArrayList<>(), characteristics = new ArrayList<>(), deposits = new ArrayList<>(List.of("[]"));
            for (JsonNode a : v.path("assignments")) {
                known(a, "member", "value", "characteristic", "labels");
                boolean characteristic = a.path("characteristic").asBoolean();
                Model.Key key = model.key(m.created(), a.get("member").asText(), characteristic);
                JsonNode decl = model.member(key), value = a.get("value");
                if (divides(value) && (characteristic || decl.has("timeline"))) throw DmnCode.OBJECT_CREATION.refuse("a division in the value of " + key.name());
                if (characteristic) {
                    if (decl.has("timeline")) throw DmnCode.OBJECT_CREATION.refuse("a time-dependent characteristic, " + key.name());
                    Val x = expr(value, env);
                    if (x.rep() != BOOL) throw DmnCode.ASSIGNMENT.refuse(x.rep() + " to " + key.name());
                    characteristics.add("if " + x.code() + " = true then " + lit(key.name()) + " else null");
                    continue;
                }
                attributes.add("{key: " + lit(key.name()) + ", value: " + (decl.has("timeline") ? perDay(value, env, key, decl) : "{" + (nested(decl.get("datatype")) ? "w" : field(decl.get("datatype"))) + ": " + text(value, env, key, decl) + "}") + "}");
                deposits.add(deposit(value, env));
            }
            String row = "{label: " + lit("oc" + m.index() + "::") + " + " + s + ", objectType: " + lit(m.created()) + ", attributes: " + (attributes.isEmpty() ? "null" : "context([" + String.join(", ", attributes) + "])")
                    + ", characteristics: [" + String.join(", ", characteristics) + "][item != null], of: " + s + ", v: " + m.index() + ", r: " + lit(Model.name(f)) + ", s: " + list(texts(f.path("statuteAnnotations")))
                    + ", ch: distinct values(concatenate(" + String.join(", ", deposits) + "))}";
            String made = "(for " + s + " in " + population(m.subject()) + ".label return if " + within(v.path("validity"), makes, "false") + " then " + row + " else null)[item != null]";
            if (linked != null) made = "flatten(for " + linked + " in [context(for l1 in distinct values(concatenate(" + String.join(", ", given(m.fact())) + ")." + (m.createdRole() == 0 ? "q" : "p") + ") return {key: l1, value: true})] return " + made + ")";
            rows.add(made);
        }
        return rows.size() == 1 ? rows.get(0) : "concatenate(" + String.join(", ", rows) + ")";
    }

    /** a value as the input writes it; one that does not fit the declared decimals is a fault (EF-006) */
    private String text(JsonNode value, Env env, Model.Key key, JsonNode decl) {
        Val x = assigned(value, env, decl);
        JsonNode dt = decl.get("datatype");
        if (!x.number()) return x.code();
        if (rep(dt) == RAT) return "f_rout(" + rat(x) + ")";
        String y = var("y"), w = var("w");
        return "(for " + y + " in [" + rat(x) + "] return (for " + w + " in [" + fit(y, dt) + "] return if " + w + " != null then string(" + w + ") else if " + y + " = null then null else assert(null, false, "
                + lit("EF-006 " + key.type() + "." + key.name()) + "))[1])[1]";
    }

    /** the timeline of an assigned value: evaluated on the subject, per period in which nothing it reads changes */
    private String perDay(JsonNode value, Env env, Model.Key key, JsonNode decl) {
        grid(decl.get("timeline"));
        String p = var("p"), q = var("q"), g = var("g");
        List<String> cut = new ArrayList<>(List.of("[]"));
        cuts(value, env, cut);
        return "{timeline: (for " + q + " in [for " + p + " in f_cuts(concatenate(" + String.join(", ", cut) + ")) return {a: " + p + ", w: " + text(value, env.during(p), key, decl) + "}] return for " + g + " in f_runs(" + q
                + ", f_starts(" + q + ")) return {from: " + g + ".a, to: " + g + ".b, value: {" + field(decl.get("datatype")) + ": " + g + ".w}})[1]}";
    }

    // ---- creations of facts (ch. 5.5) and uniqueness (ch. 5.9)
    /** the links a creation lays, from an anchor to what its path reaches */
    private String linksDecision(int form) {
        List<String> rows = new ArrayList<>();
        JsonNode f = rules.get("factCreations").get(form);
        for (Linking l : linkings) {
            if (l.form() != form) continue;
            JsonNode v = l.version(), c = v.get("condition");
            String a = var("a"), t = var("t"), reach = a;
            for (JsonNode step : v.get("path"))
                if (reach.equals(a)) reach = roleLinks(step, a);
                else {
                    String x = var("x");
                    reach = "flatten(for " + x + " in " + reach + " return " + roleLinks(step, x) + ")";
                }
            // the host of a check says which of the two objects the condition is about (WF-109)
            boolean target = c != null && node(c).equals("CharacteristicCheck") && c.has("host") && !c.has("navigation") && !c.has("wholePeriod")
                    && model.chain(l.target()).contains(model.type(c.get("host").asText()));
            String anchored = c == null || target ? "true" : gate(c, Env.of(a, l.anchor(), null)), kept = target ? gate(c, Env.of(t, model.type(l.target()), null)) : "true";
            rows.add("flatten(for " + a + " in " + population(l.anchor()) + ".label return if " + within(v.path("validity"), anchored, "false") + " then (for " + t + " in distinct values(" + reach + ") return if " + kept
                    + " then {of: " + a + ", to: " + t + ", f: " + lit(Model.name(l.fact())) + ", v: " + l.index() + ", r: " + lit(Model.name(f)) + ", s: " + list(texts(f.path("statuteAnnotations"))) + "} else null)[item != null] else [])");
        }
        return rows.size() == 1 ? rows.get(0) : "concatenate(" + String.join(", ", rows) + ")";
    }

    /** a deposit for every object with a key that occurs more than once */
    private String uniquenessDecision(JsonNode form) {
        List<String> rows = new ArrayList<>();
        for (JsonNode v : form.get("versions")) {
            known(v, "sources", "scope", "validity");
            List<String> sources = new ArrayList<>();
            List<TreeMap<Units.Atom, Integer>> units = new ArrayList<>();
            for (JsonNode source : v.get("sources")) {
                known(source, "objectType", "keys");
                String s = var("s"), type = model.type(source.get("objectType").asText());
                List<Attr> keys = new ArrayList<>();
                for (String k : texts(source.get("keys"))) {
                    Model.Key key = model.key(type, k, false);
                    keys.add(new Attr(s, key, model.member(key)));
                }
                String tuples = "[" + (v.has("scope") ? s + "o" : "\"\"");
                for (int i = 0; i < keys.size(); i++) tuples += " + string(string length(" + s + "k" + i + ")) + \":\" + " + s + "k" + i;
                tuples += "]";
                for (int i = keys.size() - 1; i >= 0; i--) { // in the order of the keys: a key after an empty one is not read
                    Attr k = keys.get(i);
                    if (units.size() < i + 1 && sources.isEmpty()) units.addAll(Collections.nCopies(i + 1 - units.size(), null));
                    TreeMap<Units.Atom, Integer> unit = Units.of(k.decl().get("datatype"));
                    if (units.get(i) != null && !units.get(i).equals(unit)) throw DmnCode.INCOMPATIBLE_UNITS.refuse("in the keys of " + Model.name(form));
                    units.set(i, unit);
                    tuples = "flatten(for " + s + "k" + i + " in " + carried(k) + "[item != null] return " + tuples + ")";
                }
                if (keys.stream().filter(k -> k.decl().has("timeline")).count() > 1) tuples = "assert([], false, \"EF-024 more than one time-dependent key\")";
                tuples = "distinct values(" + tuples + ")";
                if (v.has("scope")) tuples = "flatten(for " + s + "p in [" + roleLinks(v.get("scope"), s) + "] return for " + s + "o in [if count(" + s + "p) = 0 then \"\" else string(string length(" + s + "p[1])) + \":\" + " + s + "p[1]] return for "
                        + s + "t in " + tuples + " return if count(" + s + "p) = 0 then null else " + s + "t)[item != null]";
                sources.add("flatten(for " + s + " in " + population(type) + ".label return for " + s + "u in " + tuples + " return {id: " + s + ", k: " + s + "u})");
            }
            String r = var("r"), l = var("l");
            rows.add(within(v.path("validity"), "flatten(for " + r + " in [" + (sources.size() == 1 ? sources.get(0) : "concatenate(" + String.join(", ", sources) + ")") + "] return for " + l + " in distinct values((for " + r + "x in " + r
                    + " return if count(" + r + ".k[item = " + r + "x.k]) > 1 then " + r + "x.id else null)[item != null]) return {rule: " + lit(Model.name(form)) + ", id: " + l + ", ch: \"EF-026\"})", "[]"));
        }
        return rows.size() == 1 ? rows.get(0) : "concatenate(" + String.join(", ", rows) + ")";
    }

    /** the values a key has, each as a text that equal values share; one with a timeline has every value it ever carries */
    private String carried(Attr k) {
        JsonNode dt = k.decl().get("datatype");
        Val.Rep rep = rep(dt);
        if (rep == NESTED) throw DmnCode.UNIQUENESS.refuse("over a " + node(dt));
        if (rep == RAT) throw DmnCode.UNIQUENESS.refuse("over a number without declared decimals, " + k.key().name());
        String values = !k.decl().has("timeline") ? "[" + member(k.label(), k.key().type(), k.key().name()).code() + "]" : null;
        if (values == null) {
            String segments = derived.contains(k.key()) ? timeline(k)
                    : "f_tl(f_in(" + k.label() + ", " + lit(k.key().name()) + "), " + lit(field(dt)) + ", " + lit("EF-020 " + k.key().name()) + ")";
            values = "(for g1 in " + segments + " return " + raw("g1.w", rep) + ")";
        }
        return switch (rep) {
            case DEC -> "(for w1 in " + values + " return f_rout(f_r(w1)))";
            case BOOL -> "(for w1 in " + values + " return if w1 = null then null else string(w1))";
            default -> node(dt).equals("Enumeration") ? "(for w1 in " + values + " return if w1 = null then null else lower case(w1))" : values;
        };
    }

    private String consistencyDecision(JsonNode form) {
        List<String> rows = new ArrayList<>();
        for (JsonNode v : form.get("versions")) {
            known(v, "subject", "assertion", "validity");
            String s = var("s"), type = model.type(v.get("subject").asText());
            if (openInput) { // it reports where its assertion is established false
                String c = var("c"), x = var("x");
                rows.add("flatten(for " + s + " in " + population(type) + ".label return for " + x + " in distinct values(" + within(v.path("validity"), bind(c, effect(v.get("assertion"), Env.of(s, type, null)).code(),
                        "if f_fault(" + c + ".s) then assert([], false, " + c + ".s) else concatenate(if " + c + ".v = false then [\"EF-025\"] else [], " + c + ".ch)"), "[]") + ") return {rule: " + lit(Model.name(form)) + ", id: " + s + ", ch: " + x + "})");
                continue;
            }
            if (divides(v.get("assertion"))) {
                depositing = true;
                String c = var("c"), holds = cond(v.get("assertion"), Env.of(s, type, null)), deposits = conditionDeposit(v.get("assertion"), Env.of(s, type, null));
                depositing = false;
                rows.add("flatten(for " + s + " in " + population(type) + ".label return for " + c + " in distinct values(" + within(v.path("validity"), "concatenate(if " + holds + " then [] else [\"EF-025\"], " + deposits + ")", "[]")
                        + ") return {rule: " + lit(Model.name(form)) + ", id: " + s + ", ch: " + c + "})");
                continue;
            }
            rows.add("(for " + s + " in " + population(type) + ".label return if " + within(v.path("validity"), cond(v.get("assertion"), Env.of(s, type, null)), "true")
                    + " then null else {rule: " + lit(Model.name(form)) + ", id: " + s + ", ch: \"EF-025\"})[item != null]");
        }
        return rows.size() == 1 ? rows.get(0) : "concatenate(" + String.join(", ", rows) + ")";
    }

    @Override
    String facts(String rule) {
        for (String kind : List.of("consistencies", "uniquenesses"))
            for (int i = 0; i < rules.path(kind).size(); i++)
                if (Model.same(Model.name(rules.get(kind).get(i)), rule)) {
                    String key = (kind.equals("consistencies") ? "consistency " : "uniqueness ") + i;
                    reads.add(key);
                    return id(key);
                }
        throw DmnCode.CONDITION.refuse("the state of a rule that is no consistency rule, " + rule);
    }

    /** the input with its names in the spelling of the declarations, as every other decision reads it */
    private String given() {
        List<String> types = new ArrayList<>();
        for (String t : model.types()) {
            Set<String> names = new LinkedHashSet<>(), marks = new LinkedHashSet<>(), roles = new LinkedHashSet<>();
            for (String d : model.chain(t)) {
                for (JsonNode m : model.members(d, false)) names.add(m.has("cell") ? m.get("cell").get("attribute").asText() : Model.name(m));
                for (JsonNode m : model.members(d, true)) marks.add(Model.name(m));
                roles.addAll(rolesFrom(d));
            }
            types.add("{t: " + lit(t) + ", a: " + list(List.copyOf(names)) + ", c: " + list(List.copyOf(marks)) + ", r: " + list(List.copyOf(roles)) + "}");
        }
        List<String> parameters = new ArrayList<>();
        for (JsonNode p : model.parameters()) parameters.add(Model.name(p));
        return "(for m1 in [[" + String.join(", ", types) + "]] return {parameters: f_respell(parameters, " + list(parameters) + "), instances: for o1 in instances return (for n1 in [f_spell(o1.objectType, m1.t)] return for t1 in [m1[item.t = n1][1]] return "
                + "if t1 = null or n1 = o1.objectType and f_known(f_keys(o1.attributes), t1.a) and f_known(f_nn(o1.characteristics), t1.c) and f_known(f_keys(o1.characteristicTimelines), t1.c) and f_known(f_keys(o1.roles), t1.r) then o1 "
                + "else context merge([o1, {objectType: n1, attributes: f_respell(o1.attributes, t1.a), characteristics: for c1 in f_nn(o1.characteristics) return f_spell(c1, t1.c), "
                + "characteristicTimelines: f_respell(o1.characteristicTimelines, t1.c), roles: f_respell(o1.roles, t1.r)}]))[1][1]})[1]";
    }

    /** the names of the roles that an object of exactly this declared type may write its links under */
    private List<String> rolesFrom(String type) {
        List<String> roles = new ArrayList<>();
        for (JsonNode f : model.facts())
            for (int i = 0; i < f.get("roles").size(); i++) // the one role of a reciprocal fact type is on both sides
                if (model.type(f.get("roles").get(i).get("objectType").asText()).equals(type)) roles.addAll(Model.names(f.get("roles").get(f.get("roles").size() - 1 - i)));
        return roles;
    }

    /**
     * What is wrong with the input, a list of messages. An undeclared name or a malformed number would be read as an
     * absent value, so each stops the evaluation, like the faults of the case input in RUNTIME-SEMANTICS ch. 5.7b.
     */
    private String inputCheck() {
        List<String> types = new ArrayList<>(), nestings = new ArrayList<>();
        for (String t : model.types()) {
            List<String> names = new ArrayList<>(), marks = new ArrayList<>(), timed = new ArrayList<>(), written = new ArrayList<>(), numbers = new ArrayList<>(), kinds = new ArrayList<>(), roles = new ArrayList<>(), dimensioned = new ArrayList<>();
            Map<String, List<String>> cells = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>();
            for (String d : model.chain(t)) {
                for (JsonNode f : model.facts())
                    for (int i = 0; i < f.get("roles").size(); i++) {
                        JsonNode far = f.get("roles").get(f.get("roles").size() - 1 - i);
                        if (model.type(f.get("roles").get(i).get("objectType").asText()).equals(d) && far.hasNonNull("plural")) for (String n : Model.names(far)) keys.add("{k: " + lit(n) + ", n: " + lit(Model.fold(Model.name(far))) + "}");
                    }
                for (JsonNode m : model.members(d, false)) {
                    if (m.has("cell")) { // the input has the cells in a list under the name of their attribute
                        cells.computeIfAbsent(m.get("cell").get("attribute").asText(), k -> new ArrayList<>()).add(list(texts(m.get("cell").get("labels"))));
                        continue;
                    }
                    names.add(Model.name(m));
                    if (nested(m.get("datatype"))) {
                        if (d.equals(t)) nestings.add("flatten(for o1 in given.instances[f_is(item.label, " + typeList(t) + ")] return for x1 in [get value(o1.attributes, " + lit(Model.name(m)) + ")] return if x1 = null then [] else "
                                + flaws("x1", m.get("datatype"), t + "." + Model.name(m)) + ")");
                        continue;
                    }
                    numeric(m, numbers);
                    kinds.add(kind(m));
                }
                roles.addAll(rolesFrom(d));
                for (JsonNode m : model.members(d, true)) {
                    (m.has("timeline") ? timed : marks).add(Model.name(m));
                    if (m.has("timeline") && derived.contains(new Model.Key(d, Model.name(m), true))) written.add(Model.name(m));
                }
            }
            cells.forEach((n, ls) -> dimensioned.add("{n: " + lit(n) + ", l: [" + String.join(", ", ls) + "]}"));
            types.add("{t: " + lit(t) + ", z: [" + String.join(", ", dimensioned) + "]" + ", a: " + list(names) + ", c: " + list(marks) + ", k: " + list(timed) + ", w: " + list(written) + ", r: " + list(roles) + ", q: [" + String.join(", ", keys) + "], y: " + list(roles.stream().filter(x -> roles.stream().filter(y -> Model.same(x, y)).count() > 1).distinct().toList()) + ", e: [" + String.join(", ", kinds) + "], d: [" + String.join(", ", numbers) + "]}");
        }
        List<String> parameters = new ArrayList<>(), numbers = new ArrayList<>(), kinds = new ArrayList<>();
        for (JsonNode p : model.parameters()) {
            parameters.add(Model.name(p));
            if (nested(p.get("datatype"))) {
                nestings.add("flatten(for x1 in [get value(given.parameters, " + lit(Model.name(p)) + ")] return if x1 = null then [] else " + flaws("x1", p.get("datatype"), "parameter " + Model.name(p)) + ")");
                continue;
            }
            numeric(p, numbers);
            kinds.add(kind(p));
        }
        // a value of another kind than the declared one would read as empty
        String unfit = "flatten(for e1 in %1$s return for v1 in f_vals(get value(%2$s, e1.n)) return if get value(v1, e1.f) = null then \"DMN-INPUT not a value of kind \" + e1.f + \": \" + e1.n "
                + "else if e1.f = \"date\" and date(v1.date) = null or e1.f = \"dateTime\" and date and time(v1.dateTime) = null then \"EF-003 no date: \" + e1.n "
                + "else if e1.l != null and not(list contains(e1.l, lower case(v1.enumeration))) then \"DMN-INPUT not a declared value: \" + e1.n else null)";
        String undeclared = "(for n1 in %s[not(list contains(%s, item))] return \"EF-040 not declared: \" + n1)";
        // a number of the input is a decimal text that fits the declared decimals (EF-004)
        String misfit = "flatten(for d1 in %s return for n1 in f_nums(get value(%s, d1.n)) return if number(n1) = null then \"DMN-INPUT not a number: \" + d1.n "
                + "else if decimal(number(n1), d1.k) != number(n1) then \"EF-004 \" + d1.n + \" \" + n1 else null)";
        List<String> checks = new ArrayList<>(List.of(
                "if count(given.instances[contains(item.label, \"::\")]) > 0 then [\"DMN-INPUT a label with :: , which made objects have\"] else []",
                "if count(distinct values(given.instances.label)) < count(given.instances) then [\"EF-039 a label occurs twice\"] else []",
                "flatten(for o1 in given.instances return for t1 in [m1[item.t = o1.objectType][1]] return if t1 = null then [\"EF-040 not declared: \" + o1.objectType] else concatenate("
                        + String.format(undeclared, "f_keys(o1.attributes)", "t1.a") + ", " + String.format(undeclared, "f_nn(o1.characteristics)", "t1.c") + ", "
                        + String.format(undeclared, "f_keys(o1.characteristicTimelines)", "t1.k") + ", "
                        + "(for n1 in f_keys(o1.characteristicTimelines)[list contains(t1.w, item)] return \"EF-041 \" + n1), "
                        + String.format(undeclared, "f_keys(o1.roles)", "t1.r") + ", "
                        + "(for n1 in f_keys(o1.roles)[list contains(t1.y, item)] return \"EF-001 a role name of two relations: \" + n1), "
                        // two keys that name one role are one statement in two places
                        + "(if count(f_keys(o1.roles)) < 2 then [] else for q1 in [for k1 in f_keys(o1.roles) return (for n1 in [t1.q[item.k = k1][1].n] return if n1 = null then k1 else n1)[1]] return if count(distinct values(q1)) < count(q1) then \"DMN-INPUT two keys for one role: \" + o1.label else null), "
                        + "(for n1 in flatten(for k1 in f_keys(o1.roles) return get value(o1.roles, k1)) return if get value(f_ix, n1) = null then \"EF-002 no object: \" + n1 else null), "
                        + String.format(unfit, "t1.e", "o1.attributes") + ", "
                        // a dimensioned attribute has cells and nothing else, another has none (ch. 5.8c)
                        + "(for n1 in f_keys(o1.attributes) return if (count(t1.z[item.n = n1]) > 0) != (get value(o1.attributes, n1).cells != null) then \"DMN-INPUT cells of an attribute without dimensions, or none of one with them: \" + n1 else null), "
                        + "flatten(for z1 in t1.z return for ls in [f_nn(get value(o1.attributes, z1.n).cells).labels] return concatenate("
                        + "for l1 in ls return if list contains(z1.l, l1) then null else (if list contains(for l2 in z1.l return lower case(string join(l2, \", \")), lower case(string join(l1, \", \"))) then \"DMN-INPUT a label not spelled as declared: \" else \"EF-034 \") + z1.n + \"[\" + string join(l1, \", \") + \"]\", "
                        + "if count(distinct values(ls)) < count(ls) then [\"EF-035 a cell occurs twice: \" + z1.n] else [])), "
                        + String.format(misfit, "t1.d", "o1.attributes") + "))",
                "if asOfDate != null and date(asOfDate) = null then [\"EF-003 no date: \" + asOfDate] else []",
                String.format(undeclared, "f_keys(given.parameters)", list(parameters)),
                String.format(unfit, "[" + String.join(", ", kinds) + "]", "given.parameters"),
                String.format(misfit, "[" + String.join(", ", numbers) + "]", "given.parameters")));
        checks.addAll(nestings);
        checks.addAll(closures());
        // a parameter read at the evaluation date has a value on it (ch. 8.4)
        for (String v : vintages)
            checks.add("if count(f_nn(f_par(" + lit(v) + ").timeline)[(item.from = null or item.from <= f_today(0)) and (item.to = null or item.to > f_today(0))]) = 0 then [" + lit("EF-013 " + v) + "] else []");
        // the links that lay a chain of objects end (ch. 6.2)
        chains.forEach((d, fact) -> checks.add("if " + id(d) + ".ends then [] else [" + lit("EF-033 " + fact) + "]"));
        return "(for m1 in [[" + String.join(", ", types) + "]] return concatenate(" + String.join(", ", checks) + ")[item != null])[1]";
    }

    /** what the case states about members and roles that have no value or no link (ch. 1.5), against what it gives them (ch. 5.7) */
    private List<String> closures() {
        List<String> types = new ArrayList<>();
        for (String t : model.types()) {
            List<String> attributes = new ArrayList<>(), marks = new ArrayList<>(), single = new ArrayList<>(), many = new ArrayList<>();
            for (String d : model.chain(t)) {
                for (JsonNode m : model.members(d, false)) if (!m.has("cell") && !m.has("timeline")) attributes.add(Model.fold(Model.name(m)));
                for (JsonNode m : model.members(d, true)) marks.add(Model.fold(Model.name(m)));
                for (JsonNode f : model.facts())
                    for (int i = 0; i < f.get("roles").size() && !f.path("reciprocal").asBoolean(); i++) {
                        JsonNode far = f.get("roles").get(1 - i);
                        if (!model.type(f.get("roles").get(i).get("objectType").asText()).equals(d)) continue;
                        if (far.path("many").asBoolean()) Model.names(far).forEach(n -> many.add(lit(Model.fold(n))));
                        else {
                            String linked = "concatenate(" + String.join(", ", given(f)) + ")" + (i == 0 ? ".p" : ".q");
                            Model.names(far).forEach(n -> single.add("{n: " + lit(Model.fold(n)) + ", l: " + linked + "}"));
                        }
                    }
            }
            types.add("{t: " + lit(t) + ", a: " + list(attributes) + ", c: " + list(marks) + ", e: [" + String.join(", ", single) + "], m: [" + String.join(", ", many) + "]}");
        }
        String names = "(for c2 in f_nn(o2.%s) return f_name(c2))", other = "(for n1 in " + names + "[not(list contains(%s, item))] return (if list contains(%s, n1) then \"DMN-INPUT a role of the other kind: \" else \"EF-040 not declared: \") + n1)";
        return List.of("if count(given.instances[item.attributesEmpty != null or item.characteristicsAbsent != null or item.rolesEmpty != null or item.rolesClosed != null]) = 0 then [] else flatten(for m2 in [["
                + String.join(", ", types) + "]] return flatten(for o2 in given.instances return for t1 in [m2[item.t = o2.objectType][1]] return concatenate(" + String.format(other, "attributesEmpty", "t1.a", "[]") + ", " + String.format(other, "characteristicsAbsent", "t1.c", "[]") + ", "
                + String.format(other, "rolesEmpty", "t1.e.n", "t1.m") + ", " + String.format(other, "rolesClosed", "t1.m", "t1.e.n") + ", "
                + "(for n1 in " + String.format(names, "characteristicsAbsent") + "[list contains(for c1 in f_nn(o2.characteristics) return f_name(c1), item)] return \"EF-047 \" + n1), "
                + "(for n1 in " + String.format(names, "attributesEmpty") + "[list contains(for c1 in f_keys(o2.attributes) return f_name(c1), item)] return \"EF-048 \" + n1), "
                + "(for n1 in " + String.format(names, "rolesEmpty") + " return if list contains(f_nn(t1.e[item.n = n1][1].l), o2.label) then \"EF-049 \" + n1 else null))))");
    }

    private static String kind(JsonNode declaration) {
        JsonNode dt = declaration.get("datatype");
        return "{n: " + lit(Model.name(declaration)) + ", f: " + lit(field(dt)) + ", l: " + (node(dt).equals("Enumeration") ? "for x1 in " + list(texts(dt.get("values"))) + " return lower case(x1)" : "null") + "}";
    }

    private static void numeric(JsonNode declaration, List<String> out) {
        JsonNode dt = declaration.get("datatype");
        if (node(dt).equals("Number") && rep(dt) == DEC) out.add("{n: " + lit(Model.name(declaration)) + ", k: " + (dt.path("whole").asBoolean() ? "0" : dt.get("decimals").asText()) + "}");
    }

    // ---- the document
    /**
     * Lowers what a key decides and first all that it reads. Keys that read each other come together: the result is the
     * place of the first open key that this one leads to, and the last to be open closes the part (Tarjan).
     */
    private int visit(Object key) {
        if (done.contains(key)) return Integer.MAX_VALUE;
        if (open.contains(key)) return open.indexOf(key);
        int place = open.size(), low = place;
        open.add(key);
        reads = new LinkedHashSet<>();
        start = "null";
        walks = new LinkedHashMap<>();
        String body, name;
        Collection<JsonNode> forms = List.of();
        if (key instanceof Model.Key m) {
            body = memberDecision(m);
            name = m.name() + " (" + m.type() + ")";
            forms = targets.get(m).forms;
        } else if (key.toString().startsWith("fact ")) {
            name = key.toString().substring(5);
            body = factDecision(model.fact(name));
        } else if (key.toString().startsWith("allocation ")) {
            JsonNode form = rules.get("allocations").get(Integer.parseInt(key.toString().substring(11)));
            body = allocationDecision(form);
            name = Model.name(form);
            forms = List.of(form);
        } else if (key.toString().startsWith("creation ")) {
            int i = Integer.parseInt(key.toString().substring(9));
            body = creationDecision(i);
            forms = List.of(rules.get("objectCreations").get(i));
            name = Model.name(rules.get("objectCreations").get(i));
        } else if (key.toString().startsWith("links ")) {
            JsonNode form = rules.get("factCreations").get(Integer.parseInt(key.toString().substring(6)));
            body = linksDecision(Integer.parseInt(key.toString().substring(6)));
            name = Model.name(form);
            forms = List.of(form);
        } else if (key.toString().startsWith("uniqueness ")) {
            JsonNode form = rules.get("uniquenesses").get(Integer.parseInt(key.toString().substring(11)));
            known(form, "name", "versions", "statuteAnnotations");
            body = uniquenessDecision(form);
            name = Model.name(form);
            forms = List.of(form);
        } else {
            JsonNode form = rules.get("consistencies").get(Integer.parseInt(key.toString().substring(12)));
            body = consistencyDecision(form);
            name = Model.name(form);
            forms = List.of(form);
        }
        bodies.put(key, new Body(body, name, forms, reads, walks));
        for (Object n : bodies.get(key).needs()) low = Math.min(low, visit(n));
        if (low < place) return low;
        List<Object> part = List.copyOf(open.subList(place, open.size()));
        open.subList(place, open.size()).clear();
        done.addAll(part);
        if (part.size() == 1 && !bodies.get(key).needs().contains(key)) decide(key, name, body, bodies.get(key).needs(), forms);
        else if (part.stream().anyMatch(Lowering::makes)) generations(part);
        else chain(part);
        return Integer.MAX_VALUE;
    }

    private void decide(Object key, String name, String body, Set<Object> needs, Collection<JsonNode> forms) {
        decisions.add(new Decision(id(key), name, key, needs.stream().map(this::id).toList(), wrap(body, needs, List.of(), null), forms));
    }

    /** a body with the helpers and the rows it reads; `inside` are the keys whose decisions are evaluated here, in their order, after the round `before` */
    private String wrap(String body, Set<Object> needs, List<Object> inside, String before) {
        List<String> entries = new ArrayList<>(), made = new ArrayList<>();
        for (Object n : needs) {
            if (n.toString().startsWith("creation ")) made.add(id(n));
            if (n instanceof Model.Key && !inside.contains(n)) entries.add(byId(n));
        }
        for (Object n : inside) {
            int link = facts(inside).indexOf(n); // the links of the round before, to which this one adds
            entries.add(id(n) + ": " + (link < 0 ? bodies.get(n).code() : "{f_before: " + before + ".x" + link + ", now: " + bodies.get(n).code() + "}.now"));
            if (n instanceof Model.Key) entries.add(byId(n));
        }
        return Helpers.wrap(body, entries, made);
    }

    private String byId(Object key) { return "k_" + id(key) + ": context(for r in " + id(key) + " return {key: r.id, value: r})"; }

    // ---- creations that feed themselves (ch. 5.5, recursive creation)
    private static boolean makes(Object key) { return key.toString().startsWith("creation ") || key.toString().startsWith("links "); }

    private static List<Object> facts(List<Object> keys) { return keys.stream().filter(k -> k.toString().startsWith("fact ")).toList(); }

    /**
     * One decision that repeats the creations until a round makes nothing new, and per creation one with its rows. What
     * a round made stays as it was made; what the creations read of each other is evaluated anew in every round.
     */
    private void generations(List<Object> part) {
        String at = part.stream().map(k -> k instanceof Model.Key m ? m.type() + "." + m.name() : bodies.get(k).name()).collect(Collectors.joining(", "));
        List<Object> makers = part.stream().filter(Lowering::makes).toList(), read = new ArrayList<>();
        Set<String> recursive = new HashSet<>();
        for (JsonNode g : rules.path("ruleGroups")) if (g.path("recursive").asBoolean()) texts(g.get("members")).forEach(m -> recursive.add(Model.fold(m)));
        if (makers.stream().noneMatch(k -> recursive.contains(Model.fold(bodies.get(k).name())))) throw DmnCode.CYCLE.refuse(at);
        while (read.size() + makers.size() < part.size()) // without the creations nothing here reads itself
            read.add(part.stream().filter(k -> !makes(k) && !read.contains(k) && bodies.get(k).needs().stream().allMatch(n -> !part.contains(n) || makes(n) || read.contains(n)))
                    .findFirst().orElseThrow(() -> DmnCode.RECURSIVE_GROUP.refuse("beside a member that depends on itself, " + at)));
        Set<Object> needs = new LinkedHashSet<>();
        for (Object k : part) needs.addAll(bodies.get(k).needs());
        String o = var("o"), i = var("i"), p = var("p"), q = var("q");
        // the generations of an object are the creations of this part at the head of its label (the creation budget)
        List<String> heads = makings.stream().filter(m -> makers.contains("creation " + m.form())).map(m -> "oc" + m.index()).toList();
        List<String> sets = new ArrayList<>(), same = new ArrayList<>(), far = new ArrayList<>(), start = new ArrayList<>();
        for (int k = 0; k < makers.size(); k++) {
            String rows = id(makers.get(k)), set = "s" + k;
            boolean objects = makers.get(k).toString().startsWith("creation ");
            sets.add(set + ": f_more(" + rows + ", " + bodies.get(makers.get(k)).code() + ", " + objects + ")");
            same.add("count(" + set + ") = count(" + rows + ")");
            if (objects) far.add("count(" + set + "[f_generation(item.label, " + list(heads) + ") > 100]) > 0");
            start.add(set + ": []");
        }
        for (Object f : facts(read)) {
            String links = "x" + facts(read).indexOf(f);
            sets.add(links + ": " + id(f));
            start.add(links + ": f_before");
        }
        String over = far.isEmpty() ? "false" : String.join(" or ", far);
        String round = "{" + String.join(", ", sets) + ", e: if " + over + " then " + lit("EF-015 the creation budget is exhausted") + " else null, r: if e != null or (" + String.join(" and ", same) + ") then \"\" else null}";
        String code = wrap(round, needs, read, q);
        for (int k = makers.size() - 1; k >= 0; k--) code = "(for " + id(makers.get(k)) + " in [" + q + ".s" + k + "] return " + code + ")[1]";
        // the loop of FEEL has no end of its own: a state that is done is only copied, and two loops keep the copies few
        String body = "(for " + o + " in 1..100 return (for " + p + " in [if " + o + " = 1 then {" + String.join(", ", start) + ", e: null, r: null} else partial[-1]] return if " + p + ".r != null then " + p + " else (for " + i
                + " in 1..100 return (for " + q + " in [if " + i + " = 1 then " + p + " else partial[-1]] return if " + q + ".r != null then " + q + " else " + code + ")[1])[-1])[1])[-1]";
        needs.removeAll(part);
        String all = "generations " + generations++, end = var("z");
        List<JsonNode> forms = new ArrayList<>();
        for (Object k : makers) forms.addAll(bodies.get(k).forms());
        decide(all, "generations of " + bodies.get(makers.get(0)).name(), "(for " + end + " in [" + body + "] return if " + end + ".e != null then assert(null, false, " + end + ".e) else if " + end
                + ".r = null then assert(null, false, \"DMN-LIMIT a recursive group of more than 10000 rounds\") else " + end + ")[1]", needs, forms);
        for (Object k : makers) decide(k, bodies.get(k).name(), id(all) + ".s" + makers.indexOf(k), new LinkedHashSet<>(List.of(all)), bodies.get(k).forms());
        for (Object k : read) decide(k, bodies.get(k).name(), bodies.get(k).code(), bodies.get(k).needs(), bodies.get(k).forms());
    }

    // ---- members that read each other along a chain of objects (ch. 6.2; IR-SPEC ch. 5.3)
    /** one decision for the depths of the objects, one that evaluates the members depth by depth, and per member one with its rows */
    private void chain(List<Object> part) {
        String at = part.stream().map(k -> k instanceof Model.Key m ? m.type() + "." + m.name() : k.toString()).collect(Collectors.joining(", "));
        for (Object k : part) if (!(k instanceof Model.Key)) throw DmnCode.CYCLE.refuse(at);
        Set<String> sides = new LinkedHashSet<>();
        for (Object k : part) for (Object n : part) bodies.get(k).walks().getOrDefault(n, List.of()).forEach(sides::addAll);
        // the relation of the chain links an object to its one predecessor, and that of a satellite links it to its one owner
        JsonNode chained = null;
        int before = -1;
        for (JsonNode f : model.facts())
            for (int i = 0; i < 2 && f.get("roles").size() == 2; i++)
                if (sides.contains(side(f, Model.name(f.get("roles").get(i)))) && comparable(filler(f, 0), filler(f, 1))) {
                    if (chained != null || written(f) || f.get("roles").get(i).path("many").asBoolean()) throw DmnCode.CYCLE.refuse(at + ", over " + Model.name(f));
                    chained = f;
                    before = i;
                }
        if (chained == null) throw DmnCode.CYCLE.refuse(at);
        String back = side(chained, Model.name(chained.get("roles").get(before))), on = side(chained, Model.name(chained.get("roles").get(1 - before)));
        Set<String> households = new LinkedHashSet<>(List.of(back)), satellites = new LinkedHashSet<>(), owned = new LinkedHashSet<>();
        for (JsonNode f : model.facts())
            for (int i = 0; i < 2 && f != chained && f.get("roles").size() == 2; i++) {
                String owner = side(f, Model.name(f.get("roles").get(i))), satellite = side(f, Model.name(f.get("roles").get(1 - i)));
                if (!sides.contains(owner) && !sides.contains(satellite) || !comparable(filler(f, i), filler(chained, 1 - before)) || comparable(filler(f, 0), filler(f, 1))) continue;
                if (written(f) || f.get("roles").get(i).path("many").asBoolean() || model.below(filler(f, 1 - i)).stream().anyMatch(t -> !owned.add(t))) throw DmnCode.CYCLE.refuse(at + ", over " + Model.name(f));
                households.addAll(List.of(owner, satellite));
                satellites.add(satellite);
            }
        for (String s : sides) if (!households.contains(s)) throw DmnCode.CYCLE.refuse(at + ", over a relation that reaches other objects of the chain");
        // within one depth a member comes after those it reads there
        List<Object> order = new ArrayList<>();
        while (order.size() < part.size()) {
            Object next = part.stream().filter(k -> !order.contains(k) && part.stream().allMatch(n -> order.contains(n)
                    || bodies.get(k).walks().getOrDefault(n, List.of()).stream().allMatch(w -> w.contains(back)))).findFirst().orElseThrow(() -> DmnCode.CYCLE.refuse(at));
            order.add(next);
        }
        Set<Object> needs = new LinkedHashSet<>();
        for (Object k : part) needs.addAll(bodies.get(k).needs());
        needs.removeAll(part);
        String depth = "depth " + chains.size(), rounds = "chain " + chains.size();
        chains.put(depth, Model.name(chained));

        Set<String> types = new LinkedHashSet<>(model.below(filler(chained, 0)));
        types.addAll(model.below(filler(chained, 1)));
        String near = satellites.stream().map(s -> ", flatten(for p1 in h1[n1] return f_nn(get value(" + s + ", p1)))").collect(Collectors.joining());
        Set<Object> world = needs.stream().filter(n -> !(n instanceof Model.Key)).collect(Collectors.toCollection(LinkedHashSet::new));
        decide(depth, "depth over " + Model.name(chained), "(for c1 in [f_all[list contains(" + list(List.copyOf(types)) + ", item.objectType)].label] return for h1 in [for n1 in 1..(count(c1) + 1) return if n1 = 1 then c1[count(f_nn(get value("
                + back + ", item))) = 0] else if count(partial[-1]) = 0 then [] else flatten(for p1 in partial[-1] return f_nn(get value(" + on + ", p1)))] return for h2 in [for n1 in 1..count(h1) return concatenate(h1[n1]" + near
                + ")] return for h3 in [flatten(h2)] return {ends: count(flatten(h1)) = count(c1), layers: (for n1 in 1..count(h2) return if n1 = 1 then concatenate(h2[1], f_all.label[not(list contains(h3, item))]) else h2[n1])[count(item) > 0]})[1][1][1][1]",
                world, List.of());

        String n = var("n"), y = var("y"), st = var("st"), steps = "null";
        for (int i = order.size() - 1; i >= 0; i--) {
            Body b = bodies.get(order.get(i));
            String code = "{m: " + i + ", r: " + b.code() + "}";
            for (Object k : b.needs())
                if (part.contains(k)) code = "(for k_" + id(k) + " in [context(for r in flatten(" + st + "[item.m = " + order.indexOf(k) + "].r) return {key: r.id, value: r})] return " + code + ")[1]";
            steps = i == order.size() - 1 ? code : "if modulo(" + n + " - 1, " + order.size() + ") = " + i + " then " + code + " else " + steps;
        }
        needs.add(depth);
        List<JsonNode> all = new ArrayList<>();
        for (Object k : order) all.addAll(bodies.get(k).forms());
        decide(rounds, "along " + Model.name(chained), "(for " + y + " in [" + id(depth) + ".layers] return if count(" + y + ") = 0 then [] else for " + n + " in 1..(count(" + y + ") * " + order.size() + ") return (for " + st
                + " in [partial] return (for f_own in [for l1 in " + y + "[floor((" + n + " - 1) / " + order.size() + ") + 1] return f_inst(l1)] return " + steps + ")[1])[1])[1]", needs, all);
        for (Object k : order) {
            Body b = bodies.get(k);
            decide(k, b.name(), "flatten(" + id(rounds) + "[item.m = " + order.indexOf(k) + "].r)", new LinkedHashSet<>(List.of(rounds)), b.forms());
        }
    }

    private String filler(JsonNode fact, int role) { return model.type(fact.get("roles").get(role).get("objectType").asText()); }

    private boolean comparable(String a, String b) { return model.chain(a).contains(b) || model.chain(b).contains(a); }

    /** whether a rule lays links of this fact type */
    private boolean written(JsonNode fact) {
        return fact.path("reciprocal").asBoolean() || makings.stream().anyMatch(m -> m.fact() == fact) || linkings.stream().anyMatch(l -> l.fact() == fact);
    }

    OperatonDmn lower() {
        for (Object k : targets.keySet()) visit(k);
        for (int i = 0; i < rules.path("objectCreations").size(); i++) visit("creation " + i);
        for (int i = 0; i < rules.path("consistencies").size(); i++) visit("consistency " + i);
        for (Linking l : linkings) visit("fact " + Model.name(l.fact()));
        for (int i = 0; i < rules.path("uniquenesses").size(); i++) visit("uniqueness " + i);
        List<String> out = decisions.stream().filter(d -> !inner(d.key())).map(Decision::id).toList();
        String rows = out.stream().map(i -> i + ": " + i).collect(Collectors.joining(", ", "{", "}"));
        // the links of a fact type hold the check of ch. 5.5, also where no rule reads them
        // the check of the input goes first, so that a wrong input is reported as such and not by a rule that reads it
        List<String> requires = new ArrayList<>(List.of("input"));
        requires.addAll(out);
        for (Linking l : linkings) if (!requires.contains(id("fact " + Model.name(l.fact())))) requires.add(id("fact " + Model.name(l.fact())));
        decisions.add(new Decision("given", "given", null, List.of(), Helpers.wrap(given(), List.of(), List.of()), List.of()));
        decisions.add(new Decision("input", "input", null, chains.keySet().stream().map(this::id).toList(), Helpers.wrap("(for u1 in [" + inputCheck() + "] return if count(u1) = 0 then true else assert(null, false, u1[1]))[1]", List.of(), List.of()), List.of()));
        decisions.add(new Decision("outcome", "outcome", null, requires, "if input = true then " + rows + " else null", List.of()));
        return new OperatonDmn(DmnWriter.write(decisions), manifest());
    }

    /** a decision that only other decisions read */
    private static boolean inner(Object key) { return Stream.of("fact ", "allocation ", "depth ", "chain ", "generations ").anyMatch(key.toString()::startsWith); }

    /** what each decision of the outcome decides, for a reader of the result */
    private JsonNode manifest() {
        ObjectNode out = new ObjectMapper().createObjectNode();
        for (Decision d : decisions) {
            if (d.key() == null || inner(d.key())) continue;
            ObjectNode o = out.putObject(d.id());
            if (d.key() instanceof Model.Key k) o.put("type", k.type()).put(k.characteristic() ? "characteristic" : "attribute", k.name());
            else if (d.key().toString().startsWith("creation ")) {
                ArrayNode links = o.put("creation", d.name()).putArray("links"); // per version of any creation
                for (Making m : makings) if (m.fact() == null) links.addNull(); else links.addObject().put("fact", Model.name(m.fact())).put("of", 1 - m.createdRole());
            } else if (d.key().toString().startsWith("links ")) {
                ArrayNode links = o.put("factCreation", d.name()).putArray("links"); // per version of this form
                for (Linking l : linkings) if (d.key().equals("links " + l.form())) links.addObject().put("fact", Model.name(l.fact())).put("of", l.anchorRole());
            } else o.put("consistency", d.name());
            ArrayNode forms = o.putArray("forms");
            d.forms().forEach(f -> forms.add(Model.name(f)));
        }
        return out;
    }
}
