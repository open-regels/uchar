package dev.uchar.operatondmn;

import static dev.uchar.operatondmn.Val.Rep.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The lowering of values and conditions to FEEL, for one literal expression at a time. */
class Expressions {
    /** a place in a rule: the subject of the form, the subject of the position (the member of a fold), the first day
     *  of the period that is evaluated (null in a value without time) and the binders in scope */
    record Env(String form, String formType, String elem, String elemType, String period, Map<String, Val> binders, Map<String, Need> needs) {
        static Env of(String label, String type, String period) { return new Env(label, type, label, type, period, Map.of(), Map.of()); }

        Env at(String type) { return new Env(form, type, elem, type, period, binders, needs); }

        Env element(String label, String type) { return new Env(form, formType, label, type, period, binders, needs); }

        Env during(String day) { return new Env(form, formType, elem, elemType, day, binders, needs); }

        Env binding(String name, Val v) {
            Map<String, Val> b = new HashMap<>(binders);
            b.put(name, v);
            Map<String, Need> n = new HashMap<>(needs);
            n.remove(name);
            return new Env(form, formType, elem, elemType, period, b, n);
        }

        Env needing(String name, Need need) {
            Map<String, Val> b = new HashMap<>(binders);
            b.remove(name);
            Map<String, Need> n = new HashMap<>(needs);
            n.put(name, need);
            return new Env(form, formType, elem, elemType, period, b, n);
        }
    }

    /** what a binder of a Let stands for: the record of its value (see `effect`) and the mark of the Let that a read of an empty one ends */
    record Need(String mark, Val value) {}

    record Attr(String label, Model.Key key, JsonNode decl) {}

    private record Check(Attr member, boolean navigated, String narrow) {}

    private record Range(String element, String type, String labels) {}

    /** one version of an object creation: its place among all versions, and where its object and its subject are linked (null without a relation) */
    record Making(int form, int index, JsonNode version, String created, String subject, JsonNode fact, int createdRole) {}

    /** one version of a creation of facts: its place among those of its form, the relation it links in and the role its anchor fills */
    record Linking(int form, int index, JsonNode version, String anchor, JsonNode fact, int anchorRole) {
        String target() { return fact.get("roles").get(1 - anchorRole).get("objectType").asText(); }
    }

    private record Param(String code, String field, Val.Rep rep, boolean temporal, TreeMap<Units.Atom, Integer> unit) {}

    private static final Set<String> COMMON = Set.of("node", "source", "designations", "origin", "type");

    final Model model;
    /** decision ids by what they decide: a member key, "fact <name>" or "consistency <i>" */
    final Map<Object, String> ids = new LinkedHashMap<>();
    /** the members that a rule or a default writes */
    final Set<Model.Key> derived = new LinkedHashSet<>();
    final List<Making> makings = new ArrayList<>();
    final List<Linking> linkings = new ArrayList<>();
    /** the parameters with a timeline that are read at the evaluation date */
    final Set<String> vintages = new LinkedHashSet<>();
    /** what the expression at hand reads */
    Set<Object> reads = new LinkedHashSet<>();
    /** per decision that the expression at hand reads, for each read the sides of the fact types it crosses from the object it starts at */
    Map<Object, List<Set<String>>> walks = new LinkedHashMap<>();
    private final Map<String, Set<String>> crossed = new HashMap<>();
    private static final Pattern STEP = Pattern.compile("d_\\w+\\.[pq]\\b|\\be\\d+\\b");
    private int fresh;
    /** whether the condition at hand is that of a writer, where a whole-period qualifier is a truth per bucket */
    private boolean gating;
    /** whether what the condition at hand deposits is kept, so that it may divide */
    boolean depositing;
    private final Set<String> openDayKinds = new LinkedHashSet<>();
    /** the binder of the counted day, which no document can name */
    private static final String DAY = "\0day";

    Expressions(Model model) { this.model = model; }

    // ---- small things
    static String lit(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray())
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\t' -> b.append("\\t");
                case '\r' -> b.append("\\r");
                default -> b.append(c);
            }
        return b.append('"').toString();
    }

    static String list(List<String> texts) { return texts.stream().map(Expressions::lit).collect(Collectors.joining(", ", "[", "]")); }

    static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(x -> out.add(x.asText()));
        return out;
    }

    static void known(JsonNode node, String... keys) {
        Set<String> all = Set.of(keys);
        node.fieldNames().forEachRemaining(k -> {
            if (!all.contains(k) && !COMMON.contains(k)) throw DmnCode.UNKNOWN_FIELD.refuse(node.path("node").asText("form") + "." + k);
        });
    }

    static String node(JsonNode n) { return n.path("node").asText(); }

    String var(String prefix) { return prefix + ++fresh; }

    static Val.Rep rep(JsonNode datatype) {
        switch (node(datatype)) {
            case "Number": return datatype.path("whole").asBoolean() || datatype.path("decimals").asInt() > 0 ? DEC : RAT;
            case "Text", "Enumeration": return TEXT;
            case "Boolean": return BOOL;
            case "Date": return datatype.path("precision").asText("day").equals("day") ? DATE : TIME;
            default:
        }
        throw DmnCode.DATATYPE.refuse(node(datatype) + (datatype.has("precision") ? " in " + datatype.get("precision").asText() + "s" : ""));
    }

    /** the key of a value of this datatype in a case document */
    static String field(JsonNode datatype) {
        return switch (node(datatype)) {
            case "Number" -> "number";
            case "Date" -> rep(datatype) == DATE ? "date" : "dateTime";
            case "Text" -> "text";
            case "Enumeration" -> "enumeration";
            case "Boolean" -> "boolean";
            default -> throw DmnCode.DATATYPE.refuse(node(datatype));
        };
    }

    static String raw(String code, Val.Rep rep) { return rep == DEC ? "number(" + code + ")" : rep == RAT ? "f_rin(" + code + ")" : rep == TIME ? "f_time(" + code + ")" : code; }

    /** an enumeration value of the input as its declared label (it ignores case) */
    static String label(String code, JsonNode datatype) {
        return node(datatype).equals("Enumeration") ? list(texts(datatype.get("values"))) + "[lower case(item) = lower case(" + code + ")][1]" : code;
    }

    // ---- decisions, links and reads
    /** the entry that holds the rows of a decision by their id; notes the dependency */
    String rows(Object key) {
        reads.add(key);
        return "k_" + id(key);
    }

    String id(Object key) {
        return ids.computeIfAbsent(key, k -> {
            String text = k instanceof Model.Key m ? m.type() + "_" + m.name() : k.toString();
            return ("d_" + (ids.size() + 1) + "_" + text).replaceAll("[^A-Za-z0-9]+", "_").replaceAll("_+$", "");
        });
    }

    /** the sides of the fact types in the code of a label; an element of a fold stands for those of its range */
    private Set<String> crossed(String code) {
        Set<String> out = new LinkedHashSet<>();
        for (Matcher m = STEP.matcher(code); m.find(); )
            if (m.group().contains(".")) out.add(m.group());
            else out.addAll(crossed.getOrDefault(m.group(), Set.of()));
        return out;
    }

    /** where the links to the objects that fill `role` stand, by the object they start at */
    String side(JsonNode fact, String role) { return id("fact " + Model.name(fact)) + "." + (Model.same(Model.name(fact.get("roles").get(0)), role) ? "q" : "p"); }

    String row(Model.Key key, String label) {
        walks.computeIfAbsent(key, k -> new ArrayList<>()).add(crossed(label));
        return "get value(" + rows(key) + ", " + label + ")";
    }

    /** labels of the objects that fill `role` of `fact`, linked to `start` */
    String links(JsonNode fact, String role, String start) {
        if (fact.path("reciprocal").asBoolean() || fact.get("roles").size() != 2) throw DmnCode.RECIPROCAL_FACT_TYPE.refuse(Model.name(fact));
        String d = "fact " + Model.name(fact);
        reads.add(d);
        for (Making m : makings)
            if (m.fact() == fact) { // a link can reach what this creation makes and the subject it is made for
                reads.add("creation " + m.form());
                population(m.subject());
            }
        for (Linking l : linkings)
            if (l.fact() == fact) { // or what another creation makes and this one links
                population(l.anchor());
                population(l.target());
            }
        return "f_nn(get value(" + side(fact, role) + ", " + start + "))";
    }

    String typeList(String type) { return list(model.below(type)); }

    /** the objects of a type and its subtypes, made ones included */
    String population(String type) {
        List<String> types = model.below(type);
        for (Making m : makings) if (types.contains(m.created())) reads.add("creation " + m.form());
        return "f_all[list contains(" + list(types) + ", item.objectType)]";
    }

    /** the objects one step along a role: a FEEL list of labels and their type */
    private String[] hop(JsonNode binding, String start) {
        JsonNode fact = model.fact(binding.get("factType").asText());
        for (JsonNode r : fact.get("roles"))
            if (Model.same(Model.name(r), binding.get("role").asText()))
                return new String[] {links(fact, Model.name(r), start), r.get("objectType").asText()};
        throw DmnCode.UNKNOWN_NAME.refuse("role " + binding.get("role").asText());
    }

    /** the objects that fill the role a binding names, linked to `start` */
    String roleLinks(JsonNode binding, String start) { return hop(binding, start)[0]; }

    Attr locate(JsonNode node, Env env) {
        known(node, "attribute", "subjectType", "anchor", "path");
        String s = node.has("anchor") ? env.form() : env.elem(), t = node.has("anchor") ? env.formType() : env.elemType();
        for (JsonNode b : node.path("path")) {
            String[] h = hop(b, s);
            s = h[0] + "[1]";
            t = h[1];
        }
        String subject = model.type(node.get("subjectType").asText());
        if (!model.chain(t).contains(subject)) throw DmnCode.READ_BESIDE_SUBJECT.refuse(node.get("attribute").asText() + " on " + t);
        Model.Key key = model.key(subject, node.get("attribute").asText(), false);
        return new Attr(s, key, model.member(key));
    }

    /** the segments {a, b, w} of a time-dependent member */
    String timeline(Attr m) {
        return derived.contains(m.key()) ? "f_nn(" + row(m.key(), m.label()) + ".t)" : given(m);
    }

    /** the segments the input gives; a value without periods is a fault where it is read, not in a cut set */
    String given(Attr m) { return given(m, true); }

    String given(Attr m, boolean read) {
        String name = lit(m.key().name());
        return m.key().characteristic() ? "f_ktl(" + m.label() + ", " + name + ")"
                : "f_tl(f_in(" + m.label() + ", " + name + "), " + lit(field(m.decl().get("datatype"))) + ", " + (read ? lit("EF-037 " + m.key().name()) : "null") + ")";
    }

    /** the value the input gives to an attribute without time */
    String givenValue(Attr m) {
        JsonNode dt = m.decl().get("datatype");
        JsonNode cell = m.decl().path("cell");
        String in = cell.isMissingNode() ? "f_in(" + m.label() + ", " + lit(m.key().name()) + ")"
                : "f_cell(" + m.label() + ", " + lit(m.key().name()) + ", " + lit(cell.get("attribute").asText()) + ", " + list(texts(cell.get("labels"))) + ")";
        return label(raw("get value(" + in + ", " + lit(field(dt)) + ")", rep(dt)), dt);
    }

    /** the value of an attribute without time of an object of this type */
    Val member(String label, String type, String attribute) {
        Model.Key key = model.key(type, attribute, false);
        return value(new Attr(label, key, model.member(key)), null);
    }

    private Val read(JsonNode node, Env env) { return value(locate(node, env), env.period()); }

    private Val value(Attr m, String period) {
        JsonNode dt = m.decl().get("datatype");
        Val.Rep rep = rep(dt);
        String code;
        if (m.decl().has("timeline")) {
            if (period == null) throw DmnCode.TEMPORAL_IN_SCALAR.refuse(m.key().name());
            code = raw("f_at(" + timeline(m) + ", " + period + ")", rep);
        } else code = derived.contains(m.key()) ? raw(row(m.key(), m.label()) + ".w", rep) : givenValue(m);
        return new Val(code, rep, Units.of(dt));
    }

    private Param param(JsonNode node) {
        known(node, "parameter");
        JsonNode p = model.parameter(node.get("parameter").asText()), dt = p.get("datatype");
        return new Param("f_par(" + lit(Model.name(p)) + ")", lit(field(dt)), rep(dt), p.has("timeline"), Units.of(dt));
    }

    private static String segments(Param p) { return "f_tl(" + p.code() + ", " + p.field() + ", \"EF-014 a parameter without its timeline\")"; }

    /** a parameter with a timeline on the day of the position; without a period that is the evaluation date (ch. 8.4) */
    private String vintage(JsonNode node, Param p, Env env) {
        if (env.period() == null) vintages.add(Model.name(model.parameter(node.get("parameter").asText())));
        return "f_at(" + segments(p) + ", " + (env.period() == null ? "f_today(0)" : env.period()) + ")";
    }

    // ---- the cut set: every day on which something the node reads can change
    void cuts(JsonNode node, Env env, List<String> out) {
        boolean whole = node.has("wholePeriod"), counts = node.path("kind").asText().equals("dayCount");
        if (whole || counts) {
            List<String> inner = new ArrayList<>();
            if (counts) cut(counted(node, env).member(), inner);
            else changes(node, env, inner);
            String all = "concatenate(" + String.join(", ", inner) + ")";
            if (inner.isEmpty()) throw DmnCode.WHOLE_PERIOD.refuse("over a value without time");
            out.add(counts ? "f_grid(f_cuts(" + all + "), " + months(node) + ")" : "f_edges(" + all + ", " + months(node.get("wholePeriod")) + ")");
        } else changes(node, env, out);
    }

    /** the length in months of the bucket a node names */
    private static int months(JsonNode node) {
        return switch (node.path("granularity").asText()) {
            case "month" -> 1;
            case "year" -> 12;
            default -> throw DmnCode.WHOLE_PERIOD.refuse("a bucket of a " + node.path("granularity").asText());
        };
    }

    private void changes(JsonNode node, Env env, List<String> out) {
        switch (node(node)) {
            case "AttributeReference" -> cut(locate(node, env), out);
            case "CharacteristicCheck" -> cut(check(node, env).member(), out);
            case "ParameterReference" -> {
                Param p = param(node);
                if (p.temporal()) for (String e : List.of(".a", ".b")) out.add(segments(p) + e);
            }
            case "TimeWindow" -> {
                for (String b : bounds(node, env)) if (b != null) out.add("[" + b + "]");
            }
            case "Aggregation", "QuantifierFold" -> {
                List<JsonNode> parts = new ArrayList<>();
                node.path("arguments").forEach(parts::add);
                for (String k : List.of("filter", "test")) if (node.has(k)) parts.add(node.get(k));
                if (ranged(node)) {
                    Range r = range(node, env);
                    List<String> inner = new ArrayList<>();
                    for (JsonNode x : parts) cuts(x, env.element(r.element(), r.type()), inner);
                    if (!inner.isEmpty()) out.add("flatten(for " + r.element() + " in " + r.labels() + " return concatenate(" + String.join(", ", inner) + "))");
                } else for (JsonNode x : parts) cuts(x, env, out);
                if (node.has("emptyFallback")) cuts(node.get("emptyFallback"), env, out);
            }
            default -> node.fields().forEachRemaining(e -> {
                if (e.getKey().equals("type") || e.getKey().equals("source")) return;
                if (e.getValue().isArray()) e.getValue().forEach(x -> { if (x.has("node")) cuts(x, env, out); });
                else if (e.getValue().has("node")) cuts(e.getValue(), env, out);
            });
        }
    }

    private void cut(Attr m, List<String> out) {
        if (!m.decl().has("timeline")) return;
        String t = derived.contains(m.key()) ? timeline(m) : given(m, false);
        out.add(t + ".a");
        out.add(t + ".b");
    }

    // ---- values
    Val expr(JsonNode node, Env env) {
        return switch (node(node)) {
            case "Literal" -> literal(node);
            case "AttributeReference" -> read(node, env);
            case "ParameterReference" -> {
                Param p = param(node);
                String v = p.temporal() ? vintage(node, p, env)
                        : "get value(" + p.code() + ", " + p.field() + ")";
                yield new Val(raw(v, p.rep()), p.rep(), p.unit());
            }
            case "ContextValue" -> {
                known(node, "name");
                yield switch (node.get("name").asText()) {
                    case "evaluationDate" -> new Val("f_today(0)", DATE);
                    case "evaluationYear" -> new Val("date(f_today(0)).year", DEC);
                    default -> throw DmnCode.CONTEXT_VALUE.refuse(node.get("name").asText());
                };
            }
            case "Binary" -> binary(node, env);
            case "Rounding" -> rounding(node, env);
            case "Clamp" -> clamp(node, env);
            case "BuiltinCall" -> builtin(node, env);
            case "IfThenElse" -> {
                known(node, "condition", "then", "else");
                Val a = expr(node.get("then"), env), b = expr(node.get("else"), env);
                TreeMap<Units.Atom, Integer> unit = Units.join(a.unit(), b.unit());
                b = scale(b, Units.convert(b.unit(), a.unit()));
                if (a.rep() != b.rep()) {
                    a = new Val(rat(a), RAT);
                    b = new Val(rat(b), RAT);
                }
                yield new Val("(if " + cond(node.get("condition"), env) + " then " + a.code() + " else " + b.code() + ")", a.rep(), unit);
            }
            case "Let" -> {
                Val x = effect(node, env);
                yield new Val(x.code() + ".v", x.rep(), x.unit());
            }
            case "TemporalRead" -> temporalRead(node, env);
            case "Unresolved" -> new Val("assert(null, false, \"EF-019 an unresolved part of the source is reached\")", node.has("type") ? rep(node.get("type")) : DEC, Units.of(node.path("type")));
            case "BinderRef" -> {
                known(node, "name");
                Val v = env.binders().get(node.get("name").asText());
                if (v == null) throw DmnCode.BINDER.refuse(node.get("name").asText());
                yield v;
            }
            case "Aggregation" -> aggregation(node, env);
            case "BoundDay" -> {
                yield env.binders().getOrDefault(DAY, new Val("assert(null, false, \"EF-010 the bound day outside a day kind and a day count\")", DATE));
            }
            default -> throw DmnCode.EXPRESSION.refuse(node(node));
        };
    }

    /** a value that is evaluated once and is empty when it is empty */
    private String whenFilled(String code, Function<String, String> body) {
        String v = var("v");
        return "(for " + v + " in [" + code + "] return if " + v + " = null then null else " + body.apply(v) + ")[1]";
    }

    /** a value times a constant */
    Val scale(Val x, Fraction c) {
        if (c.equals(Fraction.ONE)) return x;
        String k = c.decimal();
        if (k != null && x.rep() == DEC) return new Val(whenFilled(x.code(), v -> "f_x(" + v + " * " + k + ")"), DEC, x.unit());
        return new Val(whenFilled(rat(x), v -> "f_rmul(" + v + ", {n: " + c.num() + ", d: " + c.den() + "})"), RAT, x.unit());
    }

    String rat(Val x) {
        if (x.rep() == RAT) return x.code();
        if (x.rep() != DEC) throw DmnCode.OPERANDS.refuse("arithmetic over " + x.rep());
        return x.literal() ? "{n: " + x.code() + ", d: 1}" : "f_r(" + x.code() + ")";
    }

    private Val literal(JsonNode node) {
        known(node, "value");
        Map.Entry<String, JsonNode> e = node.get("value").fields().next();
        String v = e.getValue().asText();
        return switch (e.getKey()) {
            case "number" -> {
                int slash = v.indexOf('/');
                yield (slash < 0 ? new Val(v, DEC) : new Val("{n: " + v.substring(0, slash) + ", d: " + v.substring(slash + 1) + "}", RAT)).with(Units.of(node.path("type")));
            }
            case "boolean" -> new Val(v, BOOL);
            case "text", "enumeration" -> new Val(lit(v), TEXT);
            case "date" -> {
                if (v.length() != 10) throw DmnCode.DATATYPE.refuse("a date with a time");
                yield new Val(lit(v), DATE);
            }
            case "dateTime" -> {
                if (v.length() != 19 && v.length() != 23) throw DmnCode.DATATYPE.refuse("a time of day in another form");
                yield new Val(lit(v.length() == 19 ? v + ".000" : v), TIME);
            }
            default -> throw DmnCode.LITERAL.refuse(e.getKey());
        };
    }

    private static String zero(Val x) { return x.literal() ? x.code() : "f_z(" + x.code() + ")"; }

    private Val binary(JsonNode node, Env env) {
        known(node, "op", "left", "right");
        String op = node.get("op").asText();
        if (op.equals("power")) return power(node, env, null, 0);
        Val l = expr(node.get("left"), env), r = expr(node.get("right"), env);
        if ((l.rep() == DATE || l.rep() == TIME) && r.number() && (op.equals("plus") || op.equals("minus"))) {
            String n = r.rep() == DEC ? r.code() : "f_q(" + r.code() + ", 0)";
            if (op.equals("minus")) n = "-1 * f_z(" + n + ")";
            int ms = l.rep() == TIME ? clock(r.unit()) : 0;
            if (ms > 0) return new Val("f_tstep(" + l.code() + ", " + n + ", " + ms + ")", TIME);
            String kind = dayKindOf(r.unit());
            if (kind != null) return new Val(dayKindStep(l, n, kind), l.rep());
            Step step = calendar(r.unit());
            return new Val((l.rep() == DATE ? "f_dplus(" : "f_tcal(") + l.code() + ", " + n + ", \"P" + step.count() + (step.days() ? "D" : "M") + "\")", l.rep());
        }
        if (!l.number() || !r.number()) throw DmnCode.OPERANDS.refuse(op + " over " + l.rep() + " and " + r.rep());
        TreeMap<Units.Atom, Integer> unit;
        Fraction c = Fraction.ONE;
        switch (op) {
            case "plus", "minus", "reducedBy" -> {
                unit = Units.join(l.unit(), r.unit());
                r = scale(r, Units.convert(r.unit(), l.unit()));
            }
            case "percentageOf" -> unit = r.unit();
            case "times", "dividedBy", "dividedByAbs" -> {
                Units.Scaled s = Units.times(l.unit(), r.unit(), op.equals("times") ? 1 : -1);
                unit = s.unit();
                c = s.factor();
            }
            default -> throw DmnCode.OPERANDS.refuse(op);
        }
        if (op.startsWith("divided")) {
            Val q = scale(new Val("f_rdiv(" + rat(l) + ", " + rat(r) + ")", RAT, unit), c);
            return op.equals("dividedBy") ? q : new Val("round down(f_q(" + q.code() + ", 5), 5)", DEC, unit);
        }
        if (op.equals("percentageOf")) {
            l = l.rep() == DEC ? new Val("f_x(0.01 * " + zero(l) + ")", DEC) : new Val("f_rmul({n: 1, d: 100}, f_rz(" + l.code() + "))", RAT);
            op = "times";
        }
        if (l.rep() == RAT || r.rep() == RAT) {
            String a = rat(l), b = rat(r);
            if (op.equals("reducedBy")) return new Val(whenFilled(a, v -> "f_rsub(" + v + ", f_rz(" + b + "))"), RAT, unit);
            String f = op.equals("plus") ? "f_radd" : op.equals("minus") ? "f_rsub" : "f_rmul";
            return scale(new Val(f + "(f_rz(" + a + "), f_rz(" + b + "))", RAT, unit), c);
        }
        if (op.equals("reducedBy")) return new Val("f_x(" + l.code() + " - " + zero(r) + ")", DEC, unit);
        return scale(new Val("f_x(" + zero(l) + (op.equals("plus") ? " + " : op.equals("minus") ? " - " : " * ") + zero(r) + ")", DEC, unit), c);
    }

    /** the exponent of a power, which a literal gives */
    private static Fraction exponent(JsonNode node) {
        JsonNode v = node.path("right").path("value").path("number");
        if (v.isMissingNode()) throw DmnCode.POWER.refuse("with a computed exponent");
        return Fraction.parse(v.asText());
    }

    /** a power (ch. 2.2); one with a square root is rounded once, by the rounding around it, and stops without one unless it is exact */
    private Val power(JsonNode node, Env env, String mode, int decimals) {
        known(node, "op", "left", "right");
        Val x = expr(node.get("left"), env);
        Fraction e = exponent(node);
        int den = e.den().intValueExact(), num = e.num().intValueExact();
        if (!x.number() || !x.unit().isEmpty()) throw DmnCode.OPERANDS.refuse("power over " + x.rep());
        if (den > 2 || Math.abs(num) > 100) throw DmnCode.POWER.refuse("to " + e.num() + "/" + e.den());
        String base = "f_pow(" + rat(x) + ", " + num + ")";
        if (den == 1) return new Val(base, RAT);
        return mode == null ? new Val("f_root(" + rat(x) + ", " + base + ")", RAT) : new Val("f_rootr(" + rat(x) + ", " + base + ", " + lit(mode) + ", " + decimals + ")", DEC);
    }

    private record Step(boolean days, int count) {}

    /** the calendar step of a unit, by its spelling (ch. 3.8) */
    private static Step calendar(TreeMap<Units.Atom, Integer> unit) {
        if (unit.size() == 1 && unit.firstEntry().getValue() == 1)
            switch (Model.fold(unit.firstKey().abbreviation().trim())) {
                case "jaar", "jr", "jaren": return new Step(false, 12);
                case "kwartaal", "kw", "kwartalen": return new Step(false, 3);
                case "maand", "mnd", "maanden": return new Step(false, 1);
                case "week", "wk", "weken": return new Step(true, 7);
                case "dag", "dg", "dagen": return new Step(true, 1);
                default:
            }
        throw DmnCode.CALENDAR_UNIT.refuse(unit.isEmpty() ? "no unit" : unit.firstKey().abbreviation());
    }

    /** the day kind that a unit names; the calendar's own spellings go first (ch. 3.8) */
    private String dayKindOf(TreeMap<Units.Atom, Integer> unit) {
        if (unit.size() != 1 || unit.firstEntry().getValue() != 1 || clock(unit) > 0) return null;
        try {
            calendar(unit);
            return null;
        } catch (Refusal r) {
            return model.dayKindOf(unit.firstKey().abbreviation());
        }
    }

    /** whether a day is of the kind, a function of that day alone */
    private String ofKind(String kind, String day) {
        String name = Model.fold(kind);
        if (divides(model.dayKind(name))) throw DmnCode.DIVISION_IN_CONDITION.refuse("of day kind " + kind);
        if (!openDayKinds.add(name)) throw DmnCode.CYCLE.refuse("day kind " + kind);
        String code = cond(model.dayKind(name), new Env(null, null, null, null, null, Map.of(DAY, new Val(day, DATE)), Map.of()));
        openDayKinds.remove(name);
        return code;
    }

    /** the nth day of a kind after a date, or before it; an instant keeps its time of day (ch. 3.8) */
    private String dayKindStep(Val date, String count, String kind) {
        String s = var("s"), n = var("n"), o = var("o"), p = var("p"), i = var("i"), q = var("q"), d = var("d"), h = var("h");
        // the kind is asked of the date itself as well, whose answer does not count, so that a fault of every day comes before the loop
        String from = date.rep() == TIME ? "substring(" + s + ", 1, 10)" : s;
        // a loop of FEEL has no end of its own: a step whose day is found only copies it, and two loops keep the copies few
        String block = "(for " + q + " in [if " + i + " = 1 then " + p + " else partial[-1]] return if " + q + ".r != null then " + q + " else (for " + h + " in [(for " + d + " in f_walkdays(" + q + ") return if "
                + ofKind(kind, d) + " then " + d + " else null)[item != null]] return f_walk(" + q + ", " + h + "))[1])[1]";
        String walk = "f_found((for " + o + " in 1..100 return (for " + p + " in [if " + o + " = 1 then f_walkin(" + from + ", " + n + ") else partial[-1]] return if " + p + ".r != null then " + p
                + " else (for " + i + " in 1..100 return " + block + ")[-1])[1])[-1])";
        return "(for " + s + " in [" + date.code() + "] return for " + n + " in [round down(f_z(" + count + "), 0)] return if " + s + " = null or " + n + " = 0 then " + s + " else (for " + d + " in [" + from + "] return for " + h + " in [" + ofKind(kind, d) + "] return " + walk
                + (date.rep() == TIME ? " + substring(" + s + ", 11)" : "") + ")[1][1])[1][1]";
    }

    /** the milliseconds of a unit below the day, by its spelling; 0 for another */
    private static int clock(TreeMap<Units.Atom, Integer> unit) {
        if (unit.size() != 1 || unit.firstEntry().getValue() != 1) return 0;
        return switch (Model.fold(unit.firstKey().abbreviation().trim())) {
            case "uur", "u", "uren" -> 3600000;
            case "minuut", "min", "minuten" -> 60000;
            case "seconde", "sec", "s", "seconden", "secondes" -> 1000;
            case "milliseconde", "ms", "milliseconden", "millisecondes" -> 1;
            default -> 0;
        };
    }

    private Val rounding(JsonNode node, Env env) {
        known(node, "base", "mode", "decimals");
        JsonNode b = node.get("base");
        if (b.path("op").asText().equals("power") && !exponent(b).den().equals(BigInteger.ONE)) return power(b, env, node.get("mode").asText(), node.get("decimals").asInt());
        Val x = expr(b, env);
        if (!x.number()) throw DmnCode.OPERANDS.refuse("rounding of " + x.rep());
        String mode = node.get("mode").asText(), k = node.get("decimals").asText();
        String f = switch (mode) {
            case "floor" -> "floor";
            case "ceiling" -> "ceiling";
            case "halfAwayFromZero" -> "round half up";
            case "towardZero" -> "round down";
            case "awayFromZero" -> "round up";
            default -> throw DmnCode.OPERANDS.refuse("rounding " + mode);
        };
        return new Val(f + "(" + (x.rep() == DEC ? x.code() : "f_q(" + x.code() + ", " + k + ")") + ", " + k + ")", DEC, x.unit());
    }

    private Val clamp(JsonNode node, Env env) {
        known(node, "base", "minimum", "maximum");
        Val base = expr(node.get("base"), env);
        StringBuilder code = new StringBuilder("f_clamp(" + base.code());
        boolean decimals = base.rep() == DEC;
        for (String k : List.of("minimum", "maximum")) {
            Val b = node.has(k) ? expr(node.get(k), env) : new Val("null", DEC);
            b = scale(b, Units.convert(b.unit(), base.unit()));
            decimals &= b.rep() == DEC;
            code.append(", ").append(b.code());
        }
        if (!decimals) throw DmnCode.OPERANDS.refuse("a clamp over fractions");
        return new Val(code + ")", DEC, base.unit());
    }

    private record Counted(Attr member, List<JsonNode> dayTests) {}

    /** the condition of a day count: one own characteristic over time and tests of the counted day (WF-058) */
    private Counted counted(JsonNode node, Env env) {
        JsonNode f = node.path("filter");
        List<JsonNode> checks = new ArrayList<>(), days = new ArrayList<>();
        if (node(f).equals("Compound") && f.get("quantifier").asText().equals("all")) f.get("parts").forEach(p -> (node(p).equals("CharacteristicCheck") ? checks : days).add(p));
        else checks.add(f);
        if (checks.size() != 1 || !node(checks.get(0)).equals("CharacteristicCheck") || checks.get(0).path("negated").asBoolean() || checks.get(0).has("wholePeriod")
                || days.stream().anyMatch(d -> !d.path("kind").asText().equals("dayKind"))) throw DmnCode.BUILTIN.refuse("dayCount over another condition");
        Check c = check(checks.get(0), env);
        if (c.navigated() || c.narrow() != null || !c.member().decl().has("timeline")) throw DmnCode.BUILTIN.refuse("dayCount over another condition");
        return new Counted(c.member(), days);
    }

    /** the number of days in the bucket of the period on which the condition holds (ch. 3.8) */
    private Val dayCount(JsonNode node, Env env) {
        known(node, "kind", "arguments", "filter", "granularity");
        if (env.period() == null) throw DmnCode.TEMPORAL_IN_SCALAR.refuse("dayCount");
        Counted c = counted(node, env);
        String s = var("s"), d = var("d"), days = "f_days(" + s + ".a, " + s + ".b, 1)";
        if (!c.dayTests().isEmpty()) {
            String test = "true";
            for (JsonNode t : c.dayTests().reversed()) test = "(if " + cond(t, env.binding(DAY, new Val(d, DATE))) + " then " + test + " else false)";
            days = "count((for " + d + " in f_daylist(" + s + ".a, " + s + ".b) return " + test + ")[item = true])";
        }
        return new Val("f_z(sum(for " + s + " in flatten(f_clip(" + timeline(c.member()) + ", " + env.period() + ", " + months(node) + ")) return " + days + "))", DEC, Units.of(node.path("type")));
    }

    private Val builtin(JsonNode node, Env env) {
        if (node.get("kind").asText().equals("dayCount")) return dayCount(node, env);
        known(node, "kind", "arguments");
        String kind = node.get("kind").asText();
        List<Val> xs = new ArrayList<>();
        for (JsonNode a : node.get("arguments")) xs.add(expr(a, env));
        switch (kind) {
            case "yearOf", "monthOf", "dayOf":
                if (xs.get(0).rep() == DATE) return new Val("date(" + xs.get(0).code() + ")." + kind.substring(0, kind.length() - 2), DEC);
                if (xs.get(0).rep() == TIME) return new Val("number(substring(" + xs.get(0).code() + ", " + (kind.equals("yearOf") ? "1, 4" : kind.equals("monthOf") ? "6, 2" : "9, 2") + "))", DEC);
                break;
            case "dateWith", "dateTimeWith", "easterSunday":
                if (xs.stream().anyMatch(x -> x.rep() != DEC) || xs.size() != (kind.equals("dateWith") ? 3 : kind.equals("dateTimeWith") ? 7 : 1)) break;
                return new Val((kind.equals("dateWith") ? "f_dwith(" : kind.equals("dateTimeWith") ? "f_twith(" : "f_easter(") + xs.stream().map(Val::code).collect(Collectors.joining(", ")) + ")", kind.equals("dateTimeWith") ? TIME : DATE);
            case "absoluteValue":
                if (xs.get(0).rep() == DEC) return new Val("abs(" + xs.get(0).code() + ")", DEC, xs.get(0).unit());
                break;
            case "duration", "absoluteDuration":
                TreeMap<Units.Atom, Integer> unit = Units.of(node.path("type"));
                Val a = xs.get(0), b = xs.get(1);
                if (a.rep() != b.rep() || a.rep() != DATE && a.rep() != TIME) break;
                int ms = a.rep() == TIME ? clock(unit) : 0;
                if (a.rep() == TIME && ms == 0) {
                    b = new Val("f_until(" + a.code() + ", " + b.code() + ")", DATE);
                    a = new Val("substring(" + a.code() + ", 1, 10)", DATE);
                }
                String of = dayKindOf(unit);
                if (of != null) {
                    if (xs.get(0).rep() == TIME) throw DmnCode.CALENDAR_UNIT.refuse("days of a kind between two instants");
                    String f = var("a"), t = var("b"), d = var("d"), count = "count((for " + d + " in f_between(" + f + ", " + t + ") return " + ofKind(of, d) + ")[item = true])";
                    return new Val("(for " + f + " in [" + a.code() + "] return for " + t + " in [" + b.code() + "] return if " + f + " = null or " + t + " = null then null else "
                            + (kind.equals("duration") ? "(if " + t + " < " + f + " then -1 else 1) * " : "") + count + ")[1][1]", DEC, unit);
                }
                Step step = ms > 0 ? null : calendar(unit);
                String code = (ms > 0 ? "f_span(" : step.days() ? "f_days(" : "f_months(") + a.code() + ", " + b.code() + ", " + (ms > 0 ? ms : step.count()) + ")";
                return new Val(kind.equals("duration") ? code : "abs(" + code + ")", DEC, unit);
            default:
        }
        throw DmnCode.BUILTIN.refuse(kind + (xs.isEmpty() ? "" : " of " + xs.get(0).rep()));
    }

    /** the value of a timeline on a date (ch. 3.3); an empty date reads nothing */
    private Val temporalRead(JsonNode node, Env env) {
        known(node, "base", "date");
        JsonNode base = node.get("base"), date = node.get("date");
        Val d = expr(date, env);
        if (d.rep() != DATE) throw DmnCode.OPERANDS.refuse("a read at " + d.rep());
        String at = var("d");
        if (node(base).equals("AttributeReference")) {
            Attr m = locate(base, env);
            if (!m.decl().has("timeline")) throw DmnCode.EXPRESSION.refuse("TemporalRead of a value without time");
            Val.Rep rep = rep(m.decl().get("datatype"));
            return new Val(raw("(for " + at + " in [" + d.code() + "] return if " + at + " = null then null else f_at(" + timeline(m) + ", " + at + "))[1]", rep), rep, Units.of(m.decl().get("datatype")));
        }
        if (!node(base).equals("ParameterReference")) throw DmnCode.EXPRESSION.refuse("TemporalRead of " + node(base));
        Param p = param(base);
        if (!p.temporal()) throw DmnCode.EXPRESSION.refuse("TemporalRead of a value without time");
        if (date.path("name").asText().equals("evaluationDate")) vintages.add(Model.name(model.parameter(base.get("parameter").asText())));
        return new Val(raw("(for " + at + " in [" + d.code() + "] return if " + at + " = null then null else f_at(" + segments(p) + ", " + at + "))[1]", p.rep()), p.rep(), p.unit());
    }

    // ---- binders (ch. 10.6): what they need is evaluated where the body first reads them; a read of an empty one ends their Let
    /** the nodes that can stop the evaluation whatever they read: what holds one is evaluated only where it is read */
    private static final Set<String> FAULTY = Set.of("BuiltinCall", "ContextValue", "TemporalRead", "Unresolved", "BoundDay");

    private static boolean holds(JsonNode n, Set<String> nodes) {
        if (nodes.contains(node(n))) return true;
        for (JsonNode x : n) if (holds(x, nodes)) return true;
        return false;
    }

    /** whether the node reads a binder of a Let around it */
    private static boolean needs(JsonNode n, Env env) {
        if (node(n).equals("BinderRef") && env.needs().containsKey(n.get("name").asText())) return true;
        for (JsonNode x : n) if (needs(x, env)) return true;
        return false;
    }

    private static String bind(String name, String code, String body) { return "(for " + name + " in [" + code + "] return " + body + ")[1]"; }

    private static final Set<String> CONDITIONS = Set.of("Compound", "Comparison", "Predicate", "CharacteristicCheck", "IdentityCheck", "RoleMembership", "QuantifierFold", "TimeWindow");

    /**
     * A value or a condition as a record {v, ch, s}: its value, what its evaluation deposits, and the mark of the Let
     * that it ends, or null. The operands are evaluated in the order of ch. 5.11, and none after the one that ends it.
     */
    Val effect(JsonNode node, Env env) {
        boolean condition = CONDITIONS.contains(node(node));
        if (!needs(node, env) && !node(node).equals("Let")) {
            Val x = condition ? new Val(cond(node, env), BOOL) : expr(node, env);
            return new Val("{v: " + x.code() + ", ch: " + (condition ? conditionDeposit(node, env) : deposit(node, env)) + ", s: null}", x.rep(), x.unit());
        }
        if (node.has("wholePeriod")) throw DmnCode.BINDER.refuse("a name inside a whole period");
        return switch (node(node)) {
            case "BinderRef" -> {
                Need n = env.needs().get(node.get("name").asText());
                yield new Val("f_need(" + n.value().code() + ", " + lit(n.mark()) + ")", n.value().rep(), n.value().unit());
            }
            case "Let" -> {
                known(node, "binder", "value", "body");
                String mark = var("let"), need = var("r"), b = var("b");
                Val x = effect(node.get("value"), env);
                boolean late = holds(node.get("value"), FAULTY);
                Val body = effect(node.get("body"), env.needing(node.get("binder").asText(), new Need(mark, late ? x : new Val(need, x.rep(), x.unit()))));
                String code = bind(b, body.code(), "if " + b + ".s = " + lit(mark) + " then {v: null, ch: " + b + ".ch, s: null} else " + b);
                yield new Val(late ? code : bind(need, x.code(), code), body.rep(), body.unit());
            }
            case "IfThenElse" -> {
                known(node, "condition", "then", "else");
                Val a = effect(node.get("then"), env), b = effect(node.get("else"), env);
                Map.Entry<Val, Val> ab = alike(a, b);
                String c = var("c");
                yield new Val(bind(c, effect(node.get("condition"), env).code(), "if " + c + ".s != null then " + c + " else f_then(" + c + ".ch, if " + c + ".v then " + ab.getKey().code() + " else " + ab.getValue().code() + ")"),
                        ab.getKey().rep(), ab.getKey().unit());
            }
            case "Compound" -> new Val(compound(node, env, 0, "0"), BOOL);
            case "QuantifierFold" -> quantified(node, env);
            case "Aggregation" -> ranged(node) ? folded(node, env) : strict(node, env, false);
            default -> strict(node, env, condition);
        };
    }

    /** two records whose values get one representation and one unit */
    private Map.Entry<Val, Val> alike(Val a, Val b) {
        TreeMap<Units.Atom, Integer> unit = Units.join(a.unit(), b.unit());
        String x = var("x");
        Val va = new Val(x + ".v", a.rep(), a.unit()), vb = scale(new Val(x + ".v", b.rep(), b.unit()), Units.convert(b.unit(), a.unit()));
        if (va.rep() != vb.rep()) {
            va = new Val(rat(va), RAT);
            vb = new Val(rat(vb), RAT);
        }
        return Map.entry(new Val(changed(x, a, va), va.rep(), unit), new Val(changed(x, b, vb), va.rep(), unit));
    }

    private static String changed(String x, Val from, Val to) { return to.code().equals(x + ".v") ? from.code() : bind(x, from.code(), "{v: " + to.code() + ", ch: " + x + ".ch, s: " + x + ".s}"); }

    /** a node that evaluates all its operands, in their order: each that can stop, deposit or end a Let goes before the node */
    private Val strict(JsonNode node, Env env, boolean condition) {
        ObjectNode rest = node.deepCopy();
        List<String[]> slots = new ArrayList<>();
        for (String k : List.of("left", "right", "base", "minimum", "maximum", "operand", "date", "arguments", "emptyFallback"))
            if (node.path(k).isArray()) for (int i = 0; i < node.get(k).size(); i++) slots.add(new String[] {k, String.valueOf(i)});
            else if (node.has(k)) slots.add(new String[] {k, null});
        List<String> names = new ArrayList<>(), codes = new ArrayList<>();
        Env inner = env;
        for (String[] slot : slots) {
            JsonNode child = slot[1] == null ? node.get(slot[0]) : node.get(slot[0]).get(Integer.parseInt(slot[1]));
            if (!needs(child, env) && !divides(child) && !holds(child, FAULTY)) continue;
            String x = var("x");
            Val v = effect(child, env);
            names.add(x);
            codes.add(v.code());
            inner = inner.binding("\0" + x, new Val(x + ".v", v.rep(), v.unit()));
            ObjectNode ref = rest.objectNode().put("node", "BinderRef").put("name", "\0" + x);
            if (slot[1] == null) rest.set(slot[0], ref);
            else ((ArrayNode) rest.get(slot[0])).set(Integer.parseInt(slot[1]), ref);
        }
        if (names.isEmpty() || needs(rest, inner)) throw DmnCode.BINDER.refuse("a name inside " + node(node));
        Val x = condition ? new Val(cond(rest, inner), BOOL) : expr(rest, inner);
        String deposits = names.stream().map(n -> n + ".ch").collect(Collectors.joining(", ", "concatenate(", ", " + (condition ? conditionDeposit(rest, inner) : deposit(rest, inner)) + ")"));
        String code = "{v: " + x.code() + ", ch: " + deposits + ", s: null}";
        for (int i = names.size() - 1; i >= 0; i--) {
            String before = i == 0 ? names.get(0) : "f_then(concatenate(" + String.join(", ", names.subList(0, i).stream().map(n -> n + ".ch").toList()) + ", []), " + names.get(i) + ")";
            code = bind(names.get(i), codes.get(i), "if " + names.get(i) + ".s != null then " + before + " else " + code);
        }
        return new Val(code, x.rep(), x.unit());
    }

    /** whether the outcome of a quantifier stands with `hits` of `all` members true and `rest` to go (ch. 5.10), and whether it holds when they are none */
    private static String stands(JsonNode node, String hits, String misses, String rest) {
        String d = node.path("threshold").asText();
        return switch (node.get("quantifier").asText()) {
            case "all", "the" -> misses + " > 0";
            case "none" -> hits + " > 0";
            case "atLeast" -> hits + " >= " + d + " or " + hits + " + " + rest + " < " + d;
            case "atMost" -> hits + " > " + d + " or " + hits + " + " + rest + " <= " + d;
            case "exactly" -> hits + " > " + d + " or " + hits + " + " + rest + " < " + d;
            default -> throw DmnCode.CONDITION.refuse("quantifier " + node.get("quantifier").asText());
        };
    }

    private String outcome(JsonNode node, String hits, String misses) {
        return switch (node.get("quantifier").asText()) {
            case "all", "the" -> misses + " = 0";
            case "none" -> hits + " = 0";
            default -> hits + " " + threshold(node);
        };
    }

    private String compound(JsonNode node, Env env, int i, String hits) {
        int n = node.get("parts").size();
        String misses = "(" + i + " - " + hits + ")", done = "{v: " + outcome(node, hits, misses) + ", ch: [], s: null}";
        if (i == n) return done;
        String p = var("p"), h = var("h");
        String next = bind(p, effect(node.get("parts").get(i), env).code(), "if " + p + ".s != null then " + p + " else f_then(" + p + ".ch, " + bind(h, hits + " + (if " + p + ".v then 1 else 0)", compound(node, env, i + 1, h)) + ")");
        return "(if " + stands(node, hits, misses, String.valueOf(n - i)) + " then " + done + " else " + next + ")";
    }

    /** the members of a range that pass its filter, as a record */
    private String contributors(JsonNode node, Env env, String element) {
        Range r = range(node, env, true, element);
        if (!node.has("filter")) return "{v: " + r.labels() + ", ch: [], s: null}";
        String x = var("x"), all = var("a"), q = var("q");
        String rows = "for " + element + " in " + r.labels() + " return " + bind(x, effect(node.get("filter"), env.element(element, r.type())).code(), "{e: " + element + ", v: " + x + ".v, ch: " + x + ".ch, s: " + x + ".s}");
        return bind(all, rows, bind(q, "f_each(" + all + ")", "{v: " + all + "[item.v = true].e, ch: " + q + ".ch, s: " + q + ".s}"));
    }

    private Val quantified(JsonNode node, Env env) {
        known(node, "quantifier", "threshold", "elementType", "anchor", "filter", "test", "sourceRole", "sourcePath");
        if (!ranged(node)) throw DmnCode.FOLD.refuse("a quantifier without a role");
        Range r = range(node, env);
        String e = r.element(), es = var("es"), i = var("i"), rows = var("a"), q = var("q");
        String tests = "if count(" + es + ".v) = 0 then [] else for " + i + " in 1..count(" + es + ".v) return if count(partial[item.s != null]) > 0 or "
                + stands(node, "count(partial[item.v = true])", "count(partial[item.v = false])", "(count(" + es + ".v) + 1 - " + i + ")") + " then null else "
                + bind(e, es + ".v[" + i + "]", effect(node.get("test"), env.element(e, r.type())).code());
        return new Val(bind(es, contributors(node, env, e), "if " + es + ".s != null then {v: null, ch: " + es + ".ch, s: " + es + ".s} else f_then(" + es + ".ch, "
                + bind(rows, "(" + tests + ")[item != null]", bind(q, "f_each(" + rows + ")", "{v: " + outcome(node, "count(" + rows + "[item.v = true])", "count(" + rows + "[item.v = false])") + ", ch: " + q + ".ch, s: " + q + ".s}")) + ")"), BOOL);
    }

    private Val folded(JsonNode node, Env env) {
        known(node, "kind", "arguments", "elementType", "anchor", "filter", "emptyFallback", "sourceRole", "sourcePath", "cells");
        Range r = range(node, env);
        String e = r.element(), es = var("es"), rows = var("a"), q = var("q"), kind = node.get("kind").asText();
        String stop = "if " + es + ".s != null then {v: null, ch: " + es + ".ch, s: " + es + ".s} else f_then(" + es + ".ch, ";
        if (kind.equals("count")) return new Val(bind(es, contributors(node, env, e), stop + "{v: count(" + es + ".v), ch: [], s: null})"), DEC);
        Val x = effect(node.get("arguments").get(0), env.element(e, r.type()));
        String f = var("f");
        Val fallback = node.has("emptyFallback") ? effect(node.get("emptyFallback"), env) : null;
        Val out = reduce(kind, rows + "[item.v != null].v", x.rep(), x.unit(), fallback == null ? null : new Val(f + ".v", fallback.rep(), fallback.unit()));
        String end = "{v: " + out.code() + ", ch: [], s: null}";
        if (fallback != null) end = bind(f, fallback.code(), "if " + f + ".s != null then " + f + " else f_then(" + f + ".ch, " + end + ")");
        return new Val(bind(es, contributors(node, env, e), stop + bind(rows, "for " + e + " in " + es + ".v return " + x.code(), bind(q, "f_each(" + rows + ")",
                "if " + q + ".s != null then {v: null, ch: " + q + ".ch, s: " + q + ".s} else f_then(" + q + ".ch, " + end + ")")) + ")"), out.rep(), out.unit());
    }

    // ---- folds
    private static boolean ranged(JsonNode node) { return node.has("sourceRole") || node.has("sourcePath"); }

    /** the range of a fold, before its filter */
    private Range range(JsonNode node, Env env) { return range(node, env, false, null); }

    private Range range(JsonNode node, Env env, boolean order, String element) {
        List<JsonNode> steps = new ArrayList<>();
        if (node.has("sourceRole")) steps.add(node.get("sourceRole"));
        else node.get("sourcePath").forEach(steps::add);
        String start = node.has("anchor") ? env.form() : env.elem();
        String[] h = hop(steps.get(0), start);
        String code = order ? inOrder(h[0], steps.get(0), start) : h[0], t = model.type(h[1]);
        for (JsonNode b : steps.subList(1, steps.size())) { // the flat union: an object counts once (ch. 3.4b)
            String e = var("e");
            crossed.put(e, crossed(code));
            h = hop(b, e);
            code = "distinct values(flatten(for " + e + " in " + code + " return " + (order ? inOrder(h[0], b, e) : h[0]) + "))";
            t = model.type(h[1]);
        }
        String el = node.has("elementType") ? model.type(node.get("elementType").asText()) : t;
        if (!el.equals(t)) {
            if (model.chain(el).contains(t)) {
                code += "[f_is(item, " + typeList(el) + ")]";
                t = el;
            } else if (!model.chain(t).contains(el)) throw DmnCode.FOLD.refuse(el + " beside its role");
        }
        String e = element == null ? var("e") : element;
        crossed.put(e, crossed(code));
        return new Range(e, t, code);
    }

    private String filtered(JsonNode node, Range r, Env inner) {
        return !node.has("filter") ? r.labels() : "(for " + r.element() + " in " + r.labels() + " return if " + cond(node.get("filter"), inner)
                + " then " + r.element() + " else null)[item != null]";
    }

    private Val aggregation(JsonNode node, Env env) {
        known(node, "kind", "arguments", "elementType", "anchor", "filter", "emptyFallback", "sourceRole", "sourcePath", "cells");
        boolean cells = node.has("cells"); // a fold over the cells of one attribute
        String kind = node.get("kind").asText(), values;
        JsonNode args = node.get("arguments");
        Val.Rep rep;
        TreeMap<Units.Atom, Integer> unit;
        if (kind.equals("count") && args.size() == 1 && node(args.get(0)).equals("InstanceSetUnion")) {
            List<String> sets = new ArrayList<>();
            for (JsonNode b : branches(args.get(0))) {
                Range r = range(b, env);
                sets.add(filtered(b, r, env.element(r.element(), r.type())));
            }
            return new Val("count(distinct values(concatenate(" + String.join(", ", sets) + ", [])))", DEC);
        }
        if (ranged(node)) {
            Range r = range(node, env);
            Env inner = env.element(r.element(), r.type());
            String labels = filtered(node, r, inner);
            if (kind.equals("count")) {
                if (node.has("sourcePath")) throw DmnCode.FOLD.refuse("a count over a path");
                return new Val("count(" + labels + ")", DEC);
            }
            Val x = expr(args.get(0), inner);
            rep = x.rep();
            unit = x.unit();
            values = "(for " + r.element() + " in " + labels + " return " + x.code() + ")[item != null]";
        } else {
            if (kind.equals("total") && env.period() == null && args.size() == 1) return total(node, env);
            if (!cells && (Set.of("count", "total").contains(kind) || node.has("filter"))) throw DmnCode.FOLD.refuse(kind + " without a role");
            List<Val> xs = new ArrayList<>();
            for (JsonNode a : args) xs.add(expr(a, env));
            unit = Units.none();
            if (xs.stream().anyMatch(x -> x.rep() == RAT)) xs.replaceAll(x -> x.number() ? new Val(rat(x), RAT, x.unit()) : x);
            for (Val x : xs) unit = Units.join(unit, x.unit());
            List<String> codes = new ArrayList<>();
            rep = xs.get(0).rep();
            for (Val x : xs) {
                x = scale(x, Units.convert(x.unit(), unit));
                if (x.rep() != rep) throw DmnCode.FOLD.refuse("a list of mixed values");
                codes.add(x.code());
            }
            values = "[" + String.join(", ", codes) + "][item != null]";
        }
        // over cells the first and the last go by position, of any type (ch. 5.8c)
        if (cells && (kind.equals("first") || kind.equals("last"))) return new Val(values + (kind.equals("first") ? "[1]" : "[-1]"), rep, unit);
        return reduce(kind, values, rep, unit, node.has("emptyFallback") ? expr(node.get("emptyFallback"), env) : null);
    }

    /** the branches of a union of instance sets (ch. 3.4d), each a range with its filter */
    private static List<JsonNode> branches(JsonNode union) {
        known(union, "branches");
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode b : union.get("branches")) {
            known(b, "elementType", "sourceRole", "sourcePath", "filter", "anchor");
            ObjectNode c = b.deepCopy();
            if (!c.hasNonNull("filter")) c.remove("filter");
            out.add(c);
        }
        return out;
    }

    /** one value from a FEEL list of filled values */
    private Val reduce(String kind, String values, Val.Rep rep, TreeMap<Units.Atom, Integer> unit, Val fallback) {
        switch (kind) {
            case "filledCount": return new Val("count(" + values + ")", DEC);
            case "sum", "total": {
                String code = (rep == DEC ? "f_sum(" : "f_rsum(") + values + ")";
                if (rep != DEC && rep != RAT) throw DmnCode.FOLD.refuse(kind + " over " + rep);
                if (kind.equals("total")) return new Val((rep == DEC ? "f_z(" : "f_rz(") + code + ")", rep, unit);
                if (fallback == null) return new Val(code, rep, unit);
                // the fallback is evaluated whether it is used or not (ch. 5.11)
                Val fb = scale(fallback, Units.convert(fallback.unit(), unit));
                Val x = rep == fb.rep() ? new Val(code, rep) : new Val(rat(new Val(code, rep)), RAT);
                if (x.rep() != fb.rep()) fb = new Val(rat(fb), RAT);
                String v = var("v"), f = var("f");
                return new Val(bind(f, fb.code(), bind(v, x.code(), "if " + v + " = null then " + f + " else " + v)), x.rep(), unit);
            }
            case "minimum", "maximum", "first", "last":
                if (rep == DEC || rep == DATE || rep == TIME) return new Val((kind.equals("minimum") || kind.equals("first") ? "f_first(" : "f_last(") + values + ")", rep, unit);
                throw DmnCode.FOLD.refuse(kind + " over " + rep);
            default: throw DmnCode.FOLD.refuse(kind);
        }
    }

    static String grid(JsonNode facet) {
        if (facet.path("count").asInt(1) != 1 || facet.has("fixedStart") || facet.has("timelineName")) throw DmnCode.TIMELINE_GRID.refuse(null);
        return facet.get("granularity").asText();
    }

    /** the total over time (ch. 3.6): value times length, per period of the cut set */
    private Val total(JsonNode node, Env env) {
        JsonNode arg = node.get("arguments").get(0), when = node.get("filter");
        if (!node(arg).equals("AttributeReference")) throw DmnCode.TOTAL.refuse("of a compound value");
        Attr m = locate(arg, env);
        if (!m.decl().has("timeline")) throw DmnCode.TOTAL.refuse("of a value without time");
        if (!derived.contains(m.key()) && when == null) throw DmnCode.TOTAL.refuse("of a whole input timeline");
        String g = grid(m.decl().get("timeline")), position, own;
        int den;
        switch (g) {
            case "day" -> { position = "f_pday"; den = 1; own = "dg"; }
            case "month" -> { position = "f_pmonth"; den = 377580; own = "mnd"; }
            case "year" -> { position = "f_pyear"; den = 133590; own = "jr"; }
            default -> throw DmnCode.TOTAL.refuse("on a grid of " + g);
        }
        TreeMap<Units.Atom, Integer> unit = Units.of(m.decl().get("datatype"));
        if (!unit.isEmpty()) { // ch. 2.6 rule 8: the negative factor of the grid's own unit rises one power
            Units.Atom a = unit.entrySet().stream().filter(e -> e.getValue() < 0 && e.getKey().abbreviation().equals(own)).map(Map.Entry::getKey).findFirst()
                    .orElseThrow(() -> DmnCode.TOTAL.refuse("of a unit without " + own));
            if (unit.merge(a, 1, Integer::sum) == 0) unit.remove(a);
        }
        String k = var("k"), cs = var("cs"), p = cs + "[" + k + "]", v = var("v");
        Env at = env.during(p);
        boolean rat = rep(m.decl().get("datatype")) == RAT;
        String zero = rat ? "{n: 0, d: 1}" : "0", value = (rat ? "f_rz(" : "f_z(") + expr(arg, at).code() + ")";
        List<String> cut = new ArrayList<>();
        cuts(arg, env, cut);
        if (when != null) {
            value = "(if " + cond(when, at) + " then " + value + " else " + zero + ")";
            cuts(when, env, cut);
        }
        String length = "(if " + p + " = \"\" or " + k + " = count(" + cs + ") then assert(0, false, \"EF-036 a total over an open period\") else "
                + position + "(" + cs + "[" + k + " + 1]) - " + position + "(" + p + "))";
        String part = rat ? "(if " + v + ".n = 0 then " + zero + " else {n: f_x(" + v + ".n * " + length + "), d: " + v + ".d})"
                : "(if " + v + " = 0 then 0 else f_x(" + v + " * " + length + "))";
        String code = "(for " + cs + " in [f_cuts(concatenate(" + String.join(", ", cut) + "))] return " + (rat ? "f_rsum(" : "f_sum(") + "for " + k + " in 1..count(" + cs
                + ") return (for " + v + " in [" + value + "] return " + part + ")[1]))[1]";
        if (rat) return scale(new Val(code, RAT, unit), Fraction.of(1, den));
        return den == 1 ? new Val(code, DEC, unit) : new Val("{n: " + code + ", d: " + den + "}", RAT, unit);
    }

    // ---- conditions: always true or false, never null
    String cond(JsonNode node, Env env) {
        if (divides(node) && !depositing) throw DmnCode.DIVISION_IN_CONDITION.refuse("of this form");
        if (node.has("wholePeriod")) return wholePeriod(node, env);
        switch (node(node)) {
            case "Compound": {
                known(node, "quantifier", "threshold", "parts");
                List<String> parts = new ArrayList<>();
                for (JsonNode p : node.get("parts")) parts.add(cond(p, env));
                return switch (node.get("quantifier").asText()) {
                    // it stops at the first part that settles it (ch. 5.10); FEEL's and/or evaluate both sides
                    case "all", "the" -> parts.reversed().stream().reduce((rest, p) -> "(if " + p + " then " + rest + " else false)").orElse("true");
                    case "none" -> parts.reversed().stream().reduce("true", (rest, p) -> "(if " + p + " then false else " + rest + ")");
                    default -> "(count(" + untilSettled(node, parts) + "[item = true]) " + threshold(node) + ")";
                };
            }
            case "Comparison": return comparison(node, env);
            case "Predicate": {
                if (node.path("kind").asText().equals("dayKind")) return dayKind(node, env);
                return predicate(node, expr(node.get("operand"), env));
            }
            case "CharacteristicCheck": return characteristic(node, env);
            case "IdentityCheck": {
                known(node, "anchor", "negated");
                if (!node.path("anchor").asText().equals("form")) throw DmnCode.CONDITION.refuse("IdentityCheck");
                return "(" + env.elem() + (node.path("negated").asBoolean() ? " != " : " = ") + env.form() + ")";
            }
            case "RoleMembership": {
                known(node, "factType", "role", "negated", "counterpartType");
                JsonNode fact = model.fact(node.get("factType").asText()), roles = fact.get("roles");
                JsonNode other = Model.same(Model.name(roles.get(0)), node.get("role").asText()) ? roles.get(1) : roles.get(0);
                String code = links(fact, Model.name(other), env.elem());
                if (node.has("counterpartType")) code += "[f_is(item, " + typeList(node.get("counterpartType").asText()) + ")]";
                return "(count(" + code + ") " + (node.path("negated").asBoolean() ? "=" : ">") + " 0)";
            }
            case "QuantifierFold": {
                known(node, "quantifier", "threshold", "elementType", "anchor", "filter", "test", "sourceRole", "sourcePath");
                if (!ranged(node)) throw DmnCode.FOLD.refuse("a quantifier without a role");
                Range r = range(node, env);
                Env inner = env.element(r.element(), r.type());
                String tests;
                if (faults(node.get("test"))) { // a member after the one that settles the outcome is not tested, so its fault is none
                    String es = var("es");
                    tests = "(for " + es + " in [" + filtered(node, range(node, env, true, r.element()), inner) + "] return " + untilSettled(node, r, es, inner) + ")[1]";
                } else tests = "(for " + r.element() + " in " + filtered(node, r, inner) + " return " + cond(node.get("test"), inner) + ")";
                return switch (node.get("quantifier").asText()) {
                    case "all" -> "(count(" + tests + "[item = false]) = 0)";
                    case "none" -> "(count(" + tests + "[item = true]) = 0)";
                    default -> "(count(" + tests + "[item = true]) " + threshold(node) + ")";
                };
            }
            case "TimeWindow": {
                String d = env.period() == null ? "asOfDate" : env.period(); // without an evaluation date no window holds
                String[] b = bounds(node, env);
                List<String> parts = new ArrayList<>();
                if (b[0] != null) parts.add("f_le(" + b[0] + ", " + d + ")");
                if (b[1] != null) parts.add("f_lt(" + d + ", " + b[1] + ")");
                return parts.isEmpty() ? "true" : "(" + String.join(" and ", parts) + ")";
            }
            case "Unresolved": return "assert(false, false, \"EF-019 an unresolved part of the source is reached\")";
            default: throw DmnCode.CONDITION.refuse(node(node));
        }
    }

    /** the condition of a writer */
    String gate(JsonNode node, Env env) {
        gating = true;
        try {
            return cond(node, env);
        } finally {
            gating = false;
        }
    }

    private String predicate(JsonNode node, Val x) {
        known(node, "kind", "operand", "negated", "digits", "wholePeriod");
        boolean negated = node.path("negated").asBoolean();
        return switch (node.get("kind").asText()) {
            case "empty" -> "(" + x.code() + (negated ? " != null)" : " = null)");
            case "filled" -> "(" + x.code() + (negated ? " = null)" : " != null)");
            case "exactDigits" -> {
                if (x.rep() != TEXT) throw DmnCode.OPERANDS.refuse("exactDigits of " + x.rep());
                yield "((f_digits(" + x.code() + ", " + node.get("digits").asText() + ") = true) = " + !negated + ")";
            }
            default -> throw DmnCode.PREDICATE.refuse(node.get("kind").asText());
        };
    }

    /** a day kind of the bound day: its definition, a function of that day alone (ch. 3.8) */
    private String dayKind(JsonNode node, Env env) {
        known(node, "kind", "operand", "negated", "digits", "dayKind");
        Val day = env.binders().get(DAY);
        if (day == null || !node(node.get("operand")).equals("BoundDay")) throw DmnCode.PREDICATE.refuse("dayKind of another day");
        String code = ofKind(node.get("dayKind").asText(), day.code());
        return node.path("negated").asBoolean() ? "not(" + code + ")" : code;
    }

    /**
     * "Gedurende de gehele maand" (ch. 3.9). In the condition of a writer over time it is a truth per bucket: every day
     * of the bucket passes the test. Elsewhere it folds to one truth: every bucket in which the tested timeline has a
     * value passes. A day is read on the first day of its run, since between two changes all days are alike.
     */
    private String wholePeriod(JsonNode node, Env env) {
        boolean perBucket = env.period() != null;
        if (perBucket && (!gating || !env.elem().equals(env.form()))) throw DmnCode.WHOLE_PERIOD.refuse("inside a value over time");
        String day = var("d"), value, test;
        Env at = env.during(day);
        Attr m;
        switch (node(node)) {
            case "CharacteristicCheck" -> {
                Check c = check(node, env);
                if (c.narrow() != null || perBucket && c.navigated()) throw DmnCode.WHOLE_PERIOD.refuse("over the characteristic of another object");
                m = c.member();
                value = "(f_at(" + timeline(m) + ", " + day + ") = true)";
                test = node.path("negated").asBoolean() ? "not(" + value + ")" : value;
            }
            case "Predicate" -> {
                if (perBucket || !node(node.get("operand")).equals("AttributeReference")) throw DmnCode.WHOLE_PERIOD.refuse(node.get("kind").asText());
                m = locate(node.get("operand"), env);
                value = "(f_at(" + timeline(m) + ", " + day + ") != null)";
                test = m.decl().has("timeline") ? predicate(node, expr(node.get("operand"), at)) : null;
            }
            case "Comparison" -> {
                known(node, "op", "left", "right", "wholePeriod");
                boolean left = overTime(node.get("left"), env);
                if (left == overTime(node.get("right"), env)) throw DmnCode.WHOLE_PERIOD.refuse("a comparison of two values over time or of none");
                JsonNode other = node.get(left ? "right" : "left");
                List<String> moves = new ArrayList<>();
                cuts(other, env, moves);
                if (perBucket && !moves.isEmpty()) throw DmnCode.WHOLE_PERIOD.refuse("against a bound that changes");
                m = locate(node.get(left ? "left" : "right"), env);
                if (Set.of(DATE, TIME).contains(rep(m.decl().get("datatype")))) throw DmnCode.WHOLE_PERIOD.refuse("a comparison of dates");
                value = "(f_at(" + timeline(m) + ", " + day + ") != null)";
                test = comparison(node, expr(node.get("left"), left ? at : env), expr(node.get("right"), left ? env : at));
            }
            default -> throw DmnCode.WHOLE_PERIOD.refuse(node(node));
        }
        if (!m.decl().has("timeline")) throw DmnCode.WHOLE_PERIOD.refuse("over a value without time");
        List<String> cut = new ArrayList<>();
        cut(m, cut);
        JsonNode period = node.get("wholePeriod");
        int k = months(period);
        String code, all = "concatenate(" + String.join(", ", cut) + ")", cs = var("cs");
        if (perBucket) code = "(count((for " + day + " in flatten(f_within(" + all + ", " + env.period() + ", " + k + ")) return " + test + ")[item = false]) = 0)";
        else {
            String b = var("b"), r = var("r");
            code = "(for " + cs + " in [" + all + "] return count((for " + b + " in f_cuts(f_edges(" + cs + ", " + k + ")) return for " + r + " in [for " + day + " in flatten(f_within(" + cs + ", " + b
                    + ", " + k + ")) return {v: " + value + ", t: " + test + "}] return count(" + r + "[item.v = true]) > 0 and count(" + r + "[item.t = false]) > 0)[item = [true]]) = 0)[1]";
        }
        return period.path("negated").asBoolean() ? "not(" + code + ")" : code;
    }

    private boolean overTime(JsonNode node, Env env) {
        return node(node).equals("AttributeReference") && !node.has("path") && locate(node, env).decl().has("timeline");
    }

    /** the parts in order, each read only while the count can still change the outcome (the table of ch. 5.10) */
    private String untilSettled(JsonNode node, List<String> parts) {
        String i = var("i"), h = "count(partial[item = true])", rest = h + " + " + (parts.size() + 1) + " - " + i, d = node.get("threshold").asText(), pick = "false";
        for (int n = parts.size(); n > 0; n--) pick = "if " + i + " = " + n + " then " + parts.get(n - 1) + " else " + pick;
        String settled = switch (node.get("quantifier").asText()) {
            case "atLeast" -> h + " >= " + d + " or " + rest + " < " + d;
            case "atMost" -> h + " > " + d + " or " + rest + " <= " + d;
            default -> h + " > " + d + " or " + rest + " < " + d;
        };
        return parts.isEmpty() ? "[]" : "(for " + i + " in 1.." + parts.size() + " return if " + settled + " then null else " + pick + ")";
    }

    private static String threshold(JsonNode node) {
        String q = node.get("quantifier").asText();
        return switch (q) {
            case "atLeast" -> ">= ";
            case "atMost" -> "<= ";
            case "exactly" -> "= ";
            default -> throw DmnCode.CONDITION.refuse("quantifier " + q);
        } + node.get("threshold").asText();
    }

    private String comparison(JsonNode node, Env env) {
        known(node, "op", "left", "right");
        return comparison(node, expr(node.get("left"), env), expr(node.get("right"), env));
    }

    private String comparison(JsonNode node, Val l, Val r) {
        if (!(l.number() && r.number()) && l.rep() != r.rep()) throw DmnCode.OPERANDS.refuse("a comparison of " + l.rep() + " and " + r.rep());
        r = scale(r, Units.convert(r.unit(), l.unit()));
        boolean rat = l.rep() == RAT || r.rep() == RAT;
        String a = rat ? rat(l) : l.code(), b = rat ? rat(r) : r.code(), f = rat ? "f_r" : "f_";
        return switch (node.get("op").asText()) {
            case "equal" -> rat ? "f_req(" + a + ", " + b + ")" : l.rep() == DEC ? "(" + a + " = " + b + ")" : "f_eqs(" + a + ", " + b + ")";
            case "notEqual" -> rat ? "not(f_req(" + a + ", " + b + "))" : "not(" + a + " = " + b + ")";
            case "less", "earlier" -> f + "lt(" + a + ", " + b + ")";
            case "lessOrEqual", "earlierOrEqual" -> f + "le(" + a + ", " + b + ")";
            case "greater", "later" -> f + "lt(" + b + ", " + a + ")";
            case "greaterOrEqual", "laterOrEqual" -> f + "le(" + b + ", " + a + ")";
            default -> throw DmnCode.CONDITION.refuse("comparison " + node.get("op").asText());
        };
    }

    private Check check(JsonNode node, Env env) {
        known(node, "characteristic", "negated", "host", "anchor", "navigation", "wholePeriod");
        String s = node.has("anchor") ? env.form() : env.elem(), t = model.type(node.has("anchor") ? env.formType() : env.elemType()), narrow = null;
        boolean navigated = node.has("navigation");
        if (navigated) {
            String[] h = hop(node.get("navigation"), s);
            s = h[0] + "[1]";
            t = model.type(h[1]);
        }
        String host = node.has("host") ? model.type(node.get("host").asText()) : t;
        if (!model.chain(t).contains(host)) {
            if (!model.chain(host).contains(t)) throw DmnCode.READ_BESIDE_SUBJECT.refuse(host + " beside " + t);
            narrow = "f_is(" + s + ", " + typeList(host) + ")";
        }
        Model.Key key = model.key(host, node.get("characteristic").asText(), true);
        return new Check(new Attr(s, key, model.member(key)), navigated, narrow);
    }

    private String characteristic(JsonNode node, Env env) {
        Check c = check(node, env);
        Attr m = c.member();
        String code;
        if (m.decl().has("timeline")) {
            if (env.period() == null) throw DmnCode.TEMPORAL_IN_SCALAR.refuse(m.key().name());
            code = "(f_at(" + timeline(m) + ", " + env.period() + ") = true)";
        } else code = derived.contains(m.key()) ? "(" + row(m.key(), m.label()) + ".w = true)" : "(f_has(" + m.label() + ", " + lit(m.key().name()) + ") = true)";
        if (c.narrow() != null) code = "(" + c.narrow() + " = true and " + code + ")";
        if (node.path("negated").asBoolean()) {
            code = "not(" + code + ")";
            if (c.navigated()) code = "(" + m.label() + " != null and " + code + ")"; // an absent link is false, negated or not
        }
        return code;
    }

    private String[] bounds(JsonNode node, Env env) {
        known(node, "from", "to", "toInclusive");
        String[] out = new String[2];
        for (int i = 0; i < 2; i++) {
            JsonNode b = node.get(i == 0 ? "from" : "to");
            if (b == null) continue;
            Val x = expr(b, env);
            if (x.rep() != DATE) throw DmnCode.OPERANDS.refuse("a window bound of " + x.rep());
            out[i] = i == 1 && node.path("toInclusive").asBoolean() ? whenFilled(x.code(), v -> "string(date(" + v + ") + duration(\"P1D\"))") : x.code();
        }
        return out;
    }

    // ---- the channel of ch. 9.5: the codes a value deposits, as a second expression beside the value
    static boolean divides(JsonNode node) {
        if (node.path("op").asText().startsWith("divided") || node.path("op").asText().equals("power") && !(exponent(node).den().equals(BigInteger.ONE) && exponent(node).num().signum() >= 0)) return true;
        for (JsonNode x : node) if (divides(x)) return true;
        return false;
    }

    String deposit(JsonNode node, Env env) {
        if (!divides(node)) return "[]";
        switch (node(node)) {
            case "Binary": {
                String l = deposit(node.get("left"), env), r = deposit(node.get("right"), env);
                if (node.get("op").asText().equals("power")) {
                    String v = var("v");
                    boolean root = !exponent(node).den().equals(BigInteger.ONE), inverse = exponent(node).num().signum() < 0;
                    return "concatenate(" + l + ", " + bind(v, rat(expr(node.get("left"), env)), "if " + v + " = null then [] else " + (root ? "if " + v + ".n < 0 then [\"EF-044\"] else " : "")
                            + (inverse ? "if " + v + ".n = 0 then [\"EF-005\"] else " : "") + "[]") + ")";
                }
                if (node.get("op").asText().startsWith("divided")) {
                    String v = var("v");
                    r = "(if " + expr(node.get("left"), env).code() + " = null then [] else concatenate(" + r + ", flatten(for " + v + " in [" + rat(expr(node.get("right"), env))
                            + "] return if " + v + " = null then [\"EF-031\"] else if " + v + ".n = 0 then [\"EF-005\"] else [])))";
                }
                return "concatenate(" + l + ", " + r + ")";
            }
            case "Rounding": return deposit(node.get("base"), env);
            case "Clamp": return union(node, env, "base", "minimum", "maximum");
            case "Aggregation": { // the filter of every member, the argument of those that pass, the fallback always (ch. 5.11)
                List<String> all = new ArrayList<>(List.of(union(node, env, "emptyFallback")));
                if (node(node.get("arguments").path(0)).equals("InstanceSetUnion")) {
                    for (JsonNode b : branches(node.get("arguments").get(0)))
                        if (b.has("filter")) {
                            Range r = range(b, env);
                            all.add("flatten(for " + r.element() + " in " + r.labels() + " return " + conditionDeposit(b.get("filter"), env.element(r.element(), r.type())) + ")");
                        }
                    return "concatenate(" + String.join(", ", all) + ")";
                }
                if (!ranged(node)) {
                    if (node.has("filter") || node.get("kind").asText().equals("total")) break;
                    for (JsonNode a : node.get("arguments")) all.add(deposit(a, env));
                    return "concatenate(" + String.join(", ", all) + ")";
                }
                Range r = range(node, env);
                Env inner = env.element(r.element(), r.type());
                if (node.has("filter") && divides(node.get("filter"))) all.add("flatten(for " + r.element() + " in " + r.labels() + " return " + conditionDeposit(node.get("filter"), inner) + ")");
                if (!node.get("kind").asText().equals("count") && divides(node.get("arguments"))) all.add("flatten(for " + r.element() + " in " + filtered(node, r, inner) + " return " + deposit(node.get("arguments").get(0), inner) + ")");
                return "concatenate(" + String.join(", ", all) + ")";
            }
            case "Let": return effect(node, env).code() + ".ch";
            case "TemporalRead": return union(node, env, "date");
            case "IfThenElse":
                return "concatenate(" + conditionDeposit(node.get("condition"), env) + ", if " + cond(node.get("condition"), env) + " then " + deposit(node.get("then"), env) + " else " + deposit(node.get("else"), env) + ")";
            default:
        }
        throw DmnCode.EXPRESSION.refuse("a division inside " + node(node));
    }

    private String union(JsonNode node, Env env, String... fields) {
        List<String> all = new ArrayList<>(List.of("[]"));
        for (String f : fields) if (node.has(f)) all.add(deposit(node.get(f), env));
        return "concatenate(" + String.join(", ", all) + ")";
    }

    /** what the evaluation of a condition deposits: that of the parts it reaches (ch. 5.10) */
    String conditionDeposit(JsonNode node, Env env) {
        if (!divides(node)) return "[]";
        if (node.has("wholePeriod")) throw DmnCode.DIVISION_IN_CONDITION.refuse("over a whole period");
        switch (node(node)) {
            case "Comparison": return union(node, env, "left", "right");
            case "Predicate": {
                if (node.path("kind").asText().equals("dayKind")) break;
                return union(node, env, "operand");
            }
            case "Compound": {
                List<String> parts = new ArrayList<>(), deposits = new ArrayList<>();
                for (JsonNode p : node.get("parts")) {
                    parts.add(cond(p, env));
                    deposits.add(conditionDeposit(p, env));
                }
                String q = node.get("quantifier").asText();
                if (Set.of("all", "the", "none").contains(q)) {
                    String out = "[]";
                    for (int i = parts.size() - 1; i >= 0; i--)
                        out = "concatenate(" + deposits.get(i) + ", " + (out.equals("[]") ? "[]" : "if " + parts.get(i) + (q.equals("none") ? " then [] else " + out : " then " + out + " else []")) + ")";
                    return out;
                }
                String t = var("t");
                for (int i = 0; i < deposits.size(); i++) deposits.set(i, deposits.get(i).equals("[]") ? "[]" : "if " + t + "[" + (i + 1) + "] = null then [] else " + deposits.get(i));
                return "flatten(for " + t + " in [" + untilSettled(node, parts) + "] return concatenate(" + String.join(", ", deposits) + "))";
            }
            case "QuantifierFold": {
                Range r = range(node, env);
                Env inner = env.element(r.element(), r.type());
                String filters = node.has("filter") ? "flatten(for " + r.element() + " in " + r.labels() + " return " + conditionDeposit(node.get("filter"), inner) + ")" : "[]";
                if (!divides(node.get("test"))) return filters;
                // the tests stop at the member that settles the outcome, in the order of ch. 5.7a
                String es = var("es"), i = var("i"), t = var("t");
                return "concatenate(" + filters + ", flatten(for " + es + " in [" + filtered(node, range(node, env, true, r.element()), inner) + "] return for " + t + " in [" + untilSettled(node, r, es, inner)
                        + "] return if count(" + es + ") = 0 then [] else for " + i + " in 1..count(" + es + ") return if " + t + "[" + i + "] = null then [] else for " + r.element() + " in [" + es + "[" + i + "]] return " + conditionDeposit(node.get("test"), inner) + "))";
            }
            default:
        }
        throw DmnCode.DIVISION_IN_CONDITION.refuse("inside " + node(node));
    }

    /** per member of the list `es` the truth of the test of a quantifier fold, null from the one that settles the outcome on (ch. 3.9a) */
    private String untilSettled(JsonNode node, Range r, String es, Env inner) {
        String i = var("i"), hits = "count(partial[item = true])", rest = hits + " + count(" + es + ") + 1 - " + i, d = node.path("threshold").asText();
        String settled = switch (node.get("quantifier").asText()) {
            case "all" -> "count(partial[item = false]) > 0";
            case "none" -> hits + " > 0";
            case "atLeast" -> hits + " >= " + d + " or " + rest + " < " + d;
            case "atMost" -> hits + " > " + d + " or " + rest + " <= " + d;
            case "exactly" -> hits + " > " + d + " or " + rest + " < " + d;
            default -> throw DmnCode.CONDITION.refuse("quantifier " + node.get("quantifier").asText());
        };
        return "if count(" + es + ") = 0 then [] else for " + i + " in 1..count(" + es + ") return if " + settled + " then null else (for " + r.element() + " in [" + es + "[" + i + "]] return " + cond(node.get("test"), inner) + ")[1]";
    }

    /** the nodes of a condition whose own evaluation never stops the session */
    private static final Set<String> FAULTLESS = Set.of("Comparison", "Compound", "CharacteristicCheck", "RoleMembership", "IdentityCheck", "WholePeriod", "TimeWindow",
            "AttributeReference", "BinderRef", "Literal", "RoleBinding", "Unit", "Number", "Date", "Text", "Boolean", "Enumeration");

    /** whether the evaluation of a condition may stop the session */
    private static boolean faults(JsonNode node) {
        if (node.has("node") && !FAULTLESS.contains(node(node))) return true;
        for (JsonNode x : node) if (faults(x)) return true;
        return false;
    }

    /** the objects one step along a role from `start` in the order of ch. 5.7a: the links that the case wrote there, then the others in instance order */
    private String inOrder(String reached, JsonNode binding, String start) {
        List<String> own = new ArrayList<>();
        for (JsonNode role : model.fact(binding.get("factType").asText()).get("roles"))
            if (Model.same(Model.name(role), binding.get("role").asText()))
                for (String n : role.hasNonNull("plural") ? List.of(Model.name(role), role.get("plural").asText()) : List.of(Model.name(role)))
                    own.add("f_nn(get value(f_inst(" + start + ").roles, " + lit(n) + "))");
        return "f_order_links(" + reached + ", concatenate(" + String.join(", ", own) + "))";
    }
}
