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
import java.util.function.IntSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The lowering of values and conditions to FEEL, for one literal expression at a time. */
abstract class Expressions {
    /** a place in a rule: the subject of the form, the subject of the position (the member of a fold), the first day
     *  of the period that is evaluated (null in a value without time) and the binders in scope */
    record Env(String form, String formType, String elem, String elemType, String period, Map<String, Val> binders, Map<String, Need> needs) {
        static Env of(String label, String type, String period) { return new Env(label, type, label, type, period, Map.of(), Map.of()); }

        Env at(String type) { return new Env(form, type, elem, type, period, binders, needs); }

        Env element(String label, String type) { return new Env(form, formType, label, type, period, binders, needs); }

        Env during(String day) { return new Env(form, formType, elem, elemType, day, binders, needs); }

        Env binding(String name, Val v) {
            Map<String, Val> b = new HashMap<>(binders);
            b.put(bound(name), v);
            Map<String, Need> n = new HashMap<>(needs);
            n.remove(bound(name));
            return new Env(form, formType, elem, elemType, period, b, n);
        }

        Env needing(String name, Need need) {
            Map<String, Val> b = new HashMap<>(binders);
            b.remove(bound(name));
            Map<String, Need> n = new HashMap<>(needs);
            n.put(bound(name), need);
            return new Env(form, formType, elem, elemType, period, b, n);
        }
    }

    /** a binder as names compare; one that this class makes starts with a zero */
    private static String bound(String name) { return name.startsWith("\0") ? name : Model.fold(name); }

    /** what a binder of a Let stands for: the record of its value (see `effect`), the mark of the Let that a read of an empty one ends, and the bound of the value */
    record Need(String mark, Val value, IntSupplier bound) {}

    record Attr(String label, Model.Key key, JsonNode decl) {}

    record Check(Attr member, boolean navigated, String narrow) {}

    record Range(String element, String type, String labels) {}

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
    /** the creations whose two types have more than one relation */
    final Set<Integer> unclear = new java.util.HashSet<>();
    final List<Linking> linkings = new ArrayList<>();
    /** the first day of the grid that the member being decided lies on, "null" on the calendar */
    String start = "null";
    /** the parameters with a timeline that are read at the evaluation date */
    final Set<String> vintages = new LinkedHashSet<>();
    /** what the expression at hand reads */
    Set<Object> reads = new LinkedHashSet<>();
    /** per decision that the expression at hand reads, for each read the sides of the fact types it crosses from the object it starts at */
    Map<Object, List<Set<String>>> walks = new LinkedHashMap<>();
    final Map<String, Set<String>> crossed = new HashMap<>();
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
            case "ListType", "StructType", "SumType": return NESTED;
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
            case "ListType" -> "list";
            case "StructType" -> "struct";
            case "SumType" -> "constructor";
            default -> throw DmnCode.DATATYPE.refuse(node(datatype));
        };
    }

    static String raw(String code, Val.Rep rep) { return rep == DEC ? "number(" + code + ")" : rep == RAT ? "f_rin(" + code + ")" : rep == TIME ? "f_time(" + code + ")" : code; }

    // ---- the text of a value (ch. 1.2)
    /** no finite bound */
    private static final int EXACT = Integer.MAX_VALUE;

    private static int declared(JsonNode datatype) { return datatype.path("whole").asBoolean() ? 0 : datatype.path("decimals").asInt() == 0 ? EXACT : datatype.get("decimals").asInt(); }

    /** the most decimals a value can carry, from the declarations and the shape of the expression (ch. 2.3) */
    private int bound(JsonNode node, Env env) {
        switch (node(node)) {
            case "AttributeReference": return declared(locate(node, env).decl().get("datatype"));
            case "ParameterReference": return declared(model.parameter(node.get("parameter").asText()).get("datatype"));
            case "FieldAccess": return declared(shape(node, env).type());
            case "Rounding": return node.get("decimals").asInt();
            case "Literal": return decimals(Fraction.parse(node.get("value").get("number").asText()));
            case "BinderRef": {
                Need n = env.needs().get(bound(node.get("name").asText()));
                if (n != null) return n.bound().getAsInt();
                Val v = env.binders().get(bound(node.get("name").asText()));
                if (v != null && v.type() != null) return declared(v.type());
                break;
            }
            case "Binary": {
                JsonNode l = node.get("left"), r = node.get("right");
                String op = node.get("op").asText();
                TreeMap<Units.Atom, Integer> u = shape(l, env).unit(), w = shape(r, env).unit();
                if (Set.of("plus", "minus", "reducedBy").contains(op) && Units.convert(u, w).equals(Fraction.ONE)) return Math.max(bound(l, env), bound(r, env));
                if (Set.of("times", "dividedBy").contains(op) && Units.times(u, w, op.equals("times") ? 1 : -1).factor().equals(Fraction.ONE)) {
                    Fraction a = constant(l), b = constant(r);
                    if (op.equals("dividedBy")) return b == null || b.num().signum() == 0 ? EXACT : a != null ? decimals(a.over(b)) : scaled(bound(l, env), Fraction.ONE.over(b));
                    if (a != null || b != null) return a != null && b != null ? decimals(a.times(b)) : a != null ? scaled(bound(r, env), a) : scaled(bound(l, env), b);
                    int x = bound(l, env), y = bound(r, env);
                    return x == EXACT || y == EXACT ? EXACT : x + y;
                }
                break;
            }
            default:
        }
        throw DmnCode.EXPRESSION.refuse("the text of a " + node(node) + (node.has("op") ? " " + node.get("op").asText() : ""));
    }

    /** the kind of a value, whatever its code */
    private Val shape(JsonNode node, Env env) { return needs(node, env) ? effect(node, env) : expr(node, env); }

    private static Fraction constant(JsonNode node) { return node(node).equals("Literal") ? Fraction.parse(node.get("value").get("number").asText()) : null; }

    private static int decimals(Fraction f) { return f.decimal() == null ? EXACT : Math.max(0, new java.math.BigDecimal(f.decimal()).stripTrailingZeros().scale()); }

    /** the bound of a value of d decimals times a factor */
    private static int scaled(int d, Fraction f) {
        if (f.num().signum() == 0) return 0;
        if (d == EXACT || f.decimal() == null) return EXACT;
        int tens = 0;
        for (BigInteger n = f.num(); n.mod(BigInteger.TEN).signum() == 0; n = n.divide(BigInteger.TEN)) tens++;
        return Math.max(0, d + decimals(f) - tens);
    }

    private String text(JsonNode part, Env env) {
        known(part, "expr", "unit", "decimals");
        JsonNode node = part.get("expr");
        Val x = expr(node, env);
        if (!x.number()) return text(x);
        int d = part.has("decimals") ? part.get("decimals").asInt() : node(node).equals("Literal") ? written(node.get("value").get("number").asText()) : bound(node, env);
        return text(x, d, part.path("unit").asBoolean() ? " (" + spelled(x.unit()) + ")" : "");
    }

    /** the decimals of a literal as it is written */
    private static int written(String lexeme) { return lexeme.contains("/") ? EXACT : lexeme.contains(".") ? lexeme.length() - lexeme.indexOf('.') - 1 : 0; }

    private String text(Val x, int decimals, String unit) {
        return bind("n1", rat(x), "if n1 = null then \"\" else " + (decimals == EXACT ? "f_exact(n1)" : "f_places(n1, " + decimals + ")") + (unit.isEmpty() ? "" : " + " + lit(unit)));
    }

    private String text(Val x) {
        String v = var("v"), some = switch (x.rep()) {
            case TEXT -> v;
            case BOOL -> "if " + v + " then \"waar\" else \"onwaar\"";
            case DATE -> "f_day(" + v + ")";
            case TIME -> "f_day(" + v + ") + \" \" + substring(" + v + ", 12)";
            default -> {
                if (!node(x.type()).equals("SumType")) throw DmnCode.OPERANDS.refuse("the text of a " + node(x.type()));
                String out = "null";
                for (JsonNode c : x.type().get("constructors")) {
                    JsonNode p = c.path("payload");
                    Val held = p.isObject() ? inside(v + ".p", p) : null;
                    out = "if " + v + ".c = " + lit(Model.fold(Model.name(c))) + " then " + lit(Model.name(c)) + (held == null ? "" : " + \"(\" + " + (held.number() ? text(held, declared(p), "") : text(held)) + " + \")\"") + " else " + out;
                }
                yield out;
            }
        };
        return bind(v, x.code(), "if " + v + " = null then \"\" else " + some);
    }

    /** a unit by the symbols of its declaration: the factors of the numerator, then each of the denominator */
    private String spelled(TreeMap<Units.Atom, Integer> unit) {
        List<String> above = new ArrayList<>(), below = new ArrayList<>();
        unit.forEach((a, e) -> (e > 0 ? above : below).add(model.symbol(a.abbreviation()) + (Math.abs(e) == 1 ? "" : "^" + Math.abs(e))));
        // the order of more factors is that of the document, which the algebra of units does not keep
        if (above.size() > 1 || below.size() > 1) throw DmnCode.EXPRESSION.refuse("the text of a unit of several factors");
        return (above.isEmpty() ? "1" : above.get(0)) + (below.isEmpty() ? "" : "/" + below.get(0));
    }

    // ---- lists, records and constructor values
    static boolean nested(JsonNode datatype) { return Set.of("ListType", "StructType", "SumType").contains(node(datatype)); }

    /** a value inside a nested one, read by the datatype that declares it */
    private static Val inside(String code, JsonNode datatype) {
        return node(datatype).equals("Number") ? new Val("f_rin(" + code + ")", RAT, Units.of(datatype), datatype) : new Val(code, rep(datatype), Units.none(), datatype);
    }

    /** a value as it stands inside a nested one of this datatype */
    private String outside(Val x, JsonNode datatype) {
        if (node(datatype).equals("Number")) return "f_rout(" + rat(scale(x, Units.convert(x.unit(), Units.of(datatype)))) + ")";
        if (x.rep() != rep(datatype)) throw DmnCode.OPERANDS.refuse("a value of " + x.rep() + " for " + node(datatype));
        return x.code();
    }

    /** a value of the case format as it stands inside a nested one; the names of the input may differ from the declared ones in case and white space */
    String wire(String code, JsonNode datatype) {
        String v = var("v");
        return switch (node(datatype)) {
            case "Number" -> "f_rout(f_rin(" + code + ".number))";
            case "ListType" -> "(for " + v + " in " + code + ".list return " + wire(v, datatype.get("element")) + ")";
            case "StructType" -> bind(v, code + ".struct", fields(datatype, f -> wire("f_field(" + v + ", " + lit(Model.fold(Model.name(f))) + ")", f.get("datatype"))));
            case "SumType" -> {
                String payload = "null";
                for (JsonNode c : datatype.get("constructors"))
                    if (c.hasNonNull("payload")) payload = "if " + v + " = " + lit(Model.fold(Model.name(c))) + " then " + wire(code + ".payload", c.get("payload")) + " else " + payload;
                yield bind(v, "f_name(" + code + ".constructor)", "{c: " + v + ", p: " + payload + "}");
            }
            default -> label(raw(code + "." + field(datatype), rep(datatype)), datatype);
        };
    }

    private static String fields(JsonNode struct, Function<JsonNode, String> value) {
        List<String> all = new ArrayList<>();
        for (JsonNode f : struct.get("fields")) all.add(lit(Model.fold(Model.name(f))) + ": " + value.apply(f));
        return "{" + String.join(", ", all) + "}";
    }

    /** what is wrong with a nested value of the case format, a list of messages; `place` names its member */
    String flaws(String code, JsonNode datatype, String place) {
        String wrong = lit("DMN-INPUT not a value of kind " + field(datatype) + ": " + place), v = var("v");
        return switch (node(datatype)) {
            case "Number" -> "f_flawn(" + code + ".number, " + (rep(datatype) == RAT ? "null" : datatype.path("whole").asBoolean() ? "0" : datatype.get("decimals").asText()) + ", " + lit(place) + ")";
            case "ListType" -> "(if " + code + ".list = null then [" + wrong + "] else flatten(for " + v + " in " + code + ".list return " + flaws(v, datatype.get("element"), place) + "))";
            case "StructType" -> {
                List<String> parts = new ArrayList<>(), names = new ArrayList<>();
                for (JsonNode f : datatype.get("fields")) {
                    names.add(Model.fold(Model.name(f)));
                    parts.add(flaws("f_field(" + v + ", " + lit(Model.fold(Model.name(f))) + ")", f.get("datatype"), place + "." + Model.name(f)));
                }
                yield bind(v, code + ".struct", "if " + v + " = null then [" + wrong + "] else if not(f_same(for k1 in f_keys(" + v + ") return f_name(k1), " + list(names) + ")) then ["
                        + lit("DMN-INPUT not the declared fields: " + place) + "] else concatenate(" + String.join(", ", parts) + ", [])");
            }
            case "SumType" -> {
                String out = "[" + lit("DMN-INPUT not a declared constructor: " + place) + "]";
                for (JsonNode c : datatype.get("constructors"))
                    out = "if " + v + " = " + lit(Model.fold(Model.name(c))) + " then " + (c.hasNonNull("payload") ? flaws(code + ".payload", c.get("payload"), place + "." + Model.name(c))
                            : "(if " + code + ".payload = null then [] else [" + lit("DMN-INPUT a payload that is not declared: " + place) + "])") + " else " + out;
                yield bind(v, "if " + code + ".constructor = null then null else f_name(" + code + ".constructor)", out);
            }
            case "Date" -> "(if " + code + "." + field(datatype) + " = null then [" + wrong + "] else if " + (rep(datatype) == DATE ? "date(" : "date and time(") + code + "." + field(datatype) + ") = null then [" + lit("EF-003 no date: " + place) + "] else [])";
            default -> "(if " + label(code + "." + field(datatype), datatype) + " = null then [" + wrong + "] else [])";
        };
    }

    private static JsonNode constructor(JsonNode sum, String name) {
        for (JsonNode c : sum.get("constructors")) if (Model.same(Model.name(c), name)) return c;
        throw DmnCode.UNKNOWN_NAME.refuse("constructor " + name);
    }

    /** a value of the input that is written to a place of its own: absent, laid by a creation, or as the case format has it */
    private String supplied(String code, JsonNode datatype) {
        String v = var("v");
        return bind(v, code, "if " + v + " = null then null else if " + v + ".w != null then " + v + ".w else " + wire(v, datatype));
    }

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
    Set<String> crossed(String code) {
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
    String[] hop(JsonNode binding, String start) {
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
        if (nested(dt)) return supplied(in, dt);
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
        return new Val(code, rep, Units.of(dt), dt);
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
        boolean whole = node.has("wholePeriod"), counts = Set.of("dayCount", "timeProportionalPart").contains(node.path("kind").asText());
        if (whole || counts) {
            List<String> inner = new ArrayList<>();
            if (counts) cut(counted(node, env).member(), inner);
            else changes(node, env, inner);
            String all = "concatenate(" + String.join(", ", inner) + ")";
            if (inner.isEmpty()) throw DmnCode.WHOLE_PERIOD.refuse("over a value without time");
            out.add(counts ? "f_grid(f_cuts(" + all + "), " + months(node) + ", " + start + ")" : "f_edges(" + all + ", " + months(node.get("wholePeriod")) + ")");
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
                if (e.getValue().isArray()) e.getValue().forEach(x -> { if (x.isObject()) cuts(x, env, out); });
                else if (e.getValue().isObject()) cuts(e.getValue(), env, out);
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
                JsonNode declared = model.parameter(node.get("parameter").asText()), dt = declared.get("datatype");
                if (nested(dt)) { // an absent list is empty, any other absent parameter is a fault (ch. 10.5)
                    if (declared.has("timeline")) throw DmnCode.DATATYPE.refuse(node(dt) + " over time");
                    known(node, "parameter");
                    yield new Val(supplied(node(dt).equals("ListType") ? "get value(given.parameters, " + lit(Model.name(declared)) + ")" : "f_par(" + lit(Model.name(declared)) + ")", dt), NESTED, Units.none(), dt);
                }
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
                if (a.rep() == NESTED && b.rep() == NESTED) yield a.as("(if " + cond(node.get("condition"), env) + " then " + a.code() + " else " + b.code() + ")");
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
                yield x.as(x.code() + ".v");
            }
            case "TemporalRead" -> temporalRead(node, env);
            case "Unresolved" -> new Val("assert(null, false, \"EF-019 an unresolved part of the source is reached\")", node.has("type") ? rep(node.get("type")) : DEC, Units.of(node.path("type")));
            case "BinderRef" -> {
                known(node, "name");
                Val v = env.binders().get(bound(node.get("name").asText()));
                if (v == null) throw DmnCode.BINDER.refuse(node.get("name").asText());
                yield v;
            }
            case "Match", "Fold", "MapList", "FilterList", "Invoke" -> {
                Val x = effect(node, env);
                yield x.as(x.code() + ".v");
            }
            case "Construct" -> {
                known(node, "constructor", "argument");
                JsonNode c = constructor(node.get("type"), node.get("constructor").asText());
                String tag = lit(Model.fold(Model.name(c)));
                String code = !c.hasNonNull("payload") ? "{c: " + tag + ", p: null}" : whenFilled(outside(expr(node.get("argument"), env), c.get("payload")), v -> "{c: " + tag + ", p: " + v + "}");
                yield new Val(code, NESTED, Units.none(), node.get("type"));
            }
            case "StructLiteral" -> { // a record has no hole (ch. 11.1)
                known(node, "fields");
                String s = var("s");
                List<String> holes = new ArrayList<>();
                String all = fields(node.get("type"), f -> {
                    holes.add("get value(" + s + ", " + lit(Model.fold(Model.name(f))) + ") = null");
                    for (JsonNode w : node.get("fields")) if (Model.same(Model.name(w), Model.name(f))) return outside(expr(w.get("value"), env), f.get("datatype"));
                    throw DmnCode.UNKNOWN_NAME.refuse("no value for field " + Model.name(f));
                });
                yield new Val(bind(s, all, "if " + String.join(" or ", holes) + " then null else " + s), NESTED, Units.none(), node.get("type"));
            }
            case "FieldAccess" -> {
                known(node, "base", "field");
                Val x = expr(node.get("base"), env);
                for (JsonNode f : x.type().get("fields"))
                    if (Model.same(Model.name(f), node.get("field").asText())) yield inside("get value(" + x.code() + ", " + lit(Model.fold(Model.name(f))) + ")", f.get("datatype"));
                throw DmnCode.UNKNOWN_NAME.refuse("field " + node.get("field").asText());
            }
            case "ListLiteral" -> {
                known(node, "elements");
                List<String> all = new ArrayList<>();
                for (JsonNode x : node.get("elements")) all.add(outside(expr(x, env), node.get("type").get("element")));
                yield new Val(whole("[" + String.join(", ", all) + "]"), NESTED, Units.none(), node.get("type"));
            }
            case "TextComposition" -> {
                known(node, "parts");
                List<String> parts = new ArrayList<>();
                for (JsonNode p : node.get("parts")) parts.add(p.has("text") ? lit(p.get("text").asText()) : text(p, env));
                yield new Val("(" + String.join(" + ", parts) + ")", TEXT);
            }
            case "ListLength" -> {
                known(node, "list");
                yield new Val(whenFilled(expr(node.get("list"), env).code(), v -> "count(" + v + ")"), DEC);
            }
            case "Aggregation" -> aggregation(node, env);
            case "BoundDay" -> {
                yield env.binders().getOrDefault(DAY, new Val("assert(null, false, \"EF-010 the bound day outside a day kind and a day count\")", DATE));
            }
            default -> throw DmnCode.EXPRESSION.refuse(node(node));
        };
    }

    /** a list, or empty where one of its elements is: a list has no hole (ch. 10.1) */
    private String whole(String list) {
        String l = var("l"), h = var("h");
        return bind(l, list, "if (some " + h + " in " + l + " satisfies " + h + " = null) then null else " + l);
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
        return calendar(unit.size() == 1 && unit.firstEntry().getValue() == 1 ? unit.firstKey().abbreviation() : null, unit.isEmpty() ? "no unit" : unit.firstKey().abbreviation());
    }

    private static Step calendar(String abbreviation, String shown) {
        if (abbreviation != null)
            switch (Model.fold(abbreviation)) {
                case "jaar", "jr", "jaren": return new Step(false, 12);
                case "kwartaal", "kw", "kwartalen": return new Step(false, 3);
                case "maand", "mnd", "maanden": return new Step(false, 1);
                case "week", "wk", "weken": return new Step(true, 7);
                case "dag", "dg", "dagen": return new Step(true, 1);
                default:
            }
        throw DmnCode.CALENDAR_UNIT.refuse(shown);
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
        return new Val("f_z(sum(for " + s + " in flatten(f_clip(" + timeline(c.member()) + ", " + env.period() + ", " + months(node) + ", " + start + ")) return " + days + "))", DEC, Units.of(node.path("type")));
    }

    /** the value at the start of the bucket times the share of its days on which the condition holds (ch. 3.7) */
    private Val proportional(JsonNode node, Env env) {
        known(node, "kind", "arguments", "filter", "granularity");
        if (env.period() == null) throw DmnCode.TEMPORAL_IN_SCALAR.refuse("timeProportionalPart");
        Counted c = counted(node, env);
        Attr base = locate(node.get("arguments").get(0), env);
        if (!c.dayTests().isEmpty() || !base.decl().has("timeline") || !start.equals("null") || grid(base.decl().get("timeline")).start() != null) throw DmnCode.BUILTIN.refuse("timeProportionalPart of this form");
        int k = months(node);
        String s = var("s"), n = var("n"), b = var("b"), first = "f_bs(" + env.period() + ", " + k + ", null)", next = "f_bn(" + env.period() + ", " + k + ", null)";
        Val x = value(base, first);
        String days = "f_z(sum(for " + s + " in flatten(f_clip(" + timeline(c.member()) + ", " + env.period() + ", " + k + ", null)) return f_days(" + s + ".a, " + s + ".b, 1)))";
        return new Val(bind(n, days, "if " + n + " = 0 then null else " + bind(b, rat(x), "if " + b + " = null then null else {n: f_x(" + b + ".n * " + n + "), d: f_x(" + b + ".d * f_days(" + first + ", " + next + ", 1))}")), RAT, x.unit());
    }

    private Val builtin(JsonNode node, Env env) {
        if (node.get("kind").asText().equals("timeProportionalPart")) return proportional(node, env);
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

    static boolean holds(JsonNode n, Set<String> nodes) {
        if (nodes.contains(node(n))) return true;
        for (JsonNode x : n) if (holds(x, nodes)) return true;
        return false;
    }

    /** whether the node reads a binder of a Let around it */
    boolean needs(JsonNode n, Env env) {
        if (node(n).equals("BinderRef") && env.needs().containsKey(bound(n.get("name").asText()))) return true;
        for (JsonNode x : n) if (needs(x, env)) return true;
        return false;
    }

    static String bind(String name, String code, String body) { return "(for " + name + " in [" + code + "] return " + body + ")[1]"; }

    /** the forms that choose what they evaluate or evaluate it more than once: only their record has code */
    private static final Set<String> CONTROL = Set.of("Let", "Match", "Fold", "MapList", "FilterList", "Invoke");

    private static final Set<String> CONDITIONS = Set.of("Compound", "Comparison", "Predicate", "CharacteristicCheck", "IdentityCheck", "RoleMembership", "QuantifierFold", "TimeWindow");

    /**
     * A value or a condition as a record {v, ch, s}: its value, what its evaluation deposits, and the mark of the Let
     * that it ends, or null. The operands are evaluated in the order of ch. 5.11, and none after the one that ends it.
     */
    Val effect(JsonNode node, Env env) {
        boolean condition = CONDITIONS.contains(node(node));
        if (!needs(node, env) && !CONTROL.contains(node(node))) {
            Val x = condition ? new Val(cond(node, env), BOOL) : expr(node, env);
            return new Val("{v: " + x.code() + ", ch: " + (condition ? conditionDeposit(node, env) : deposit(node, env)) + ", s: null}", x.rep(), x.unit(), x.type());
        }
        if (node.has("wholePeriod")) throw DmnCode.BINDER.refuse("a name inside a whole period");
        return switch (node(node)) {
            case "BinderRef" -> {
                Need n = env.needs().get(bound(node.get("name").asText()));
                yield n.value().as("f_need(" + n.value().code() + ", " + lit(n.mark()) + ")");
            }
            case "Let" -> {
                known(node, "binder", "value", "body");
                String mark = var("let"), need = var("r"), b = var("b");
                Val x = effect(node.get("value"), env);
                boolean late = holds(node.get("value"), FAULTY);
                Val body = effect(node.get("body"), env.needing(node.get("binder").asText(), new Need(mark, late ? x : x.as(need), () -> bound(node.get("value"), env))));
                String code = bind(b, body.code(), "if " + b + ".s = " + lit(mark) + " then {v: null, ch: " + b + ".ch, s: null} else " + b);
                yield body.as(late ? code : bind(need, x.code(), code));
            }
            case "IfThenElse" -> {
                known(node, "condition", "then", "else");
                Val a = effect(node.get("then"), env), b = effect(node.get("else"), env);
                List<Val> ab = alike(List.of(a, b));
                String c = var("c");
                yield new Val(bind(c, effect(node.get("condition"), env).code(), "if " + c + ".s != null then " + c + " else f_then(" + c + ".ch, if " + c + ".v then " + ab.get(0).code() + " else " + ab.get(1).code() + ")"),
                        ab.get(0).rep(), ab.get(0).unit(), ab.get(0).type());
            }
            case "Match" -> match(node, env);
            case "Fold" -> fold(node, env);
            case "MapList" -> map(node, env);
            case "FilterList" -> filter(node, env);
            case "Invoke" -> invoke(node, env);
            case "Compound" -> new Val(compound(node, env, 0, "0"), BOOL);
            case "QuantifierFold" -> quantified(node, env);
            case "Aggregation" -> ranged(node) ? folded(node, env) : strict(node, env, false);
            default -> node.path("op").asText().startsWith("divided") && !node.get("left").path("name").asText().startsWith("\0") && needs(node.get("right"), env) ? division(node, env) : strict(node, env, condition);
        };
    }

    /** an empty dividend makes the quotient 0, whatever the divisor, which is not read (ch. 1.4) */
    private Val division(JsonNode node, Env env) {
        String l = var("x");
        Val left = effect(node.get("left"), env);
        ObjectNode rest = node.deepCopy();
        rest.putObject("left").put("node", "BinderRef").put("name", "\0" + l);
        Val x = effect(rest, env.binding("\0" + l, left.as(l + ".v")));
        return x.as(bind(l, left.code(), "if " + l + ".s != null then " + l + " else if " + l + ".v = null then {v: " + (x.rep() == RAT ? "{n: 0, d: 1}" : "0") + ", ch: " + l + ".ch, s: null} else " + "f_then(" + l + ".ch, " + x.code() + ")"));
    }

    /** records whose values get one representation and one unit */
    private List<Val> alike(List<Val> records) {
        TreeMap<Units.Atom, Integer> unit = records.stream().map(Val::unit).reduce(Units.none(), Units::join);
        String x = var("x");
        List<Val> values = records.stream().map(v -> scale(v.as(x + ".v"), Units.convert(v.unit(), unit))).toList();
        boolean mixed = values.stream().map(Val::rep).distinct().count() > 1;
        List<Val> out = new ArrayList<>();
        for (int i = 0; i < records.size(); i++) {
            Val v = mixed ? new Val(rat(values.get(i)), RAT) : values.get(i);
            out.add(new Val(changed(x, records.get(i), v), v.rep(), unit, v.type()));
        }
        return out;
    }

    /** what follows the record `c`, unless that ends a Let or is empty */
    private static String after(String c, String body) { return "if " + c + ".s != null then " + c + " else if " + c + ".v = null then {v: null, ch: " + c + ".ch, s: null} else f_then(" + c + ".ch, " + body + ")"; }

    private Val match(JsonNode node, Env env) {
        known(node, "scrutinee", "arms");
        String c = var("c");
        Val x = effect(node.get("scrutinee"), env);
        List<Val> arms = new ArrayList<>();
        for (JsonNode a : node.get("arms"))
            arms.add(effect(a.get("body"), !a.hasNonNull("binder") ? env : env.binding(a.get("binder").asText(), inside(c + ".v.p", constructor(x.type(), a.get("constructor").asText()).get("payload")))));
        arms = alike(arms);
        String out = arms.get(arms.size() - 1).code(); // the arms cover the declaration (WF-063)
        for (int i = arms.size() - 2; i >= 0; i--)
            out = "if " + (x.rep() == NESTED ? c + ".v.c" : "f_name(" + c + ".v)") + " = " + lit(Model.fold(node.get("arms").get(i).get("constructor").asText())) + " then " + arms.get(i).code() + " else " + out;
        return arms.get(0).as(bind(c, x.code(), after(c, out)));
    }

    /** the body of a function: it reads its parameters and nothing else around it (WF-067, WF-069) */
    private static Env closed(Env env, JsonNode function, List<Val> arguments) {
        Env e = new Env(env.form(), env.formType(), env.elem(), env.elemType(), env.period(), Map.of(), Map.of());
        for (int i = 0; i < arguments.size(); i++) e = e.binding(Model.name(function.get("parameters").get(i)), arguments.get(i));
        return e;
    }

    /** a left fold (ch. 10.2); the accumulator can become empty in it, by a division by zero */
    private Val fold(JsonNode node, Env env) {
        known(node, "list", "function", "init");
        JsonNode f = node.get("function"), held = f.get("parameters").get(0).get("datatype");
        String l = var("l"), z = var("z"), q = var("q"), p = var("p"), e = var("e"), i = var("i");
        Val list = effect(node.get("list"), env);
        boolean number = node(held).equals("Number");
        Val acc = new Val(p + ".v", number ? RAT : rep(held), Units.of(held), held);
        Val body = held(effect(f.get("body"), closed(env, f, List.of(acc, inside(e, list.type().get("element"))))), acc);
        String steps = "for " + i + " in 0..count(" + l + ".v) return if " + i + " = 0 then {v: " + z + ".v, ch: [], s: null} else " + bind(p, "partial[-1]", bind(e, l + ".v[" + i + "]", "f_then(" + p + ".ch, " + body.code() + ")"));
        return acc.as(bind(l, list.code(), after(l, bind(z, held(effect(node.get("init"), env), acc).code(), after(z, "(" + steps + ")[-1]")))));
    }

    /** a record with its value in the unit and the representation of the accumulator */
    private Val held(Val x, Val acc) {
        if (!acc.number() && x.rep() != acc.rep()) throw DmnCode.OPERANDS.refuse("a fold of " + acc.rep() + " with a step of " + x.rep());
        String y = var("y");
        return acc.as(acc.number() ? changed(y, x, new Val(rat(scale(x.as(y + ".v"), Units.convert(x.unit(), acc.unit()))), RAT)) : x.code());
    }

    private Val map(JsonNode node, Env env) {
        known(node, "list", "function");
        JsonNode f = node.get("function"), element = node.get("type").get("element");
        String l = var("l"), e = var("e"), q = var("q"), y = var("y");
        Val list = effect(node.get("list"), env), body = effect(f.get("body"), closed(env, f, List.of(inside(e, list.type().get("element")))));
        String each = changed(y, body, new Val(outside(body.as(y + ".v"), element), TEXT));
        return new Val(bind(l, list.code(), after(l, bind(q, "for " + e + " in " + l + ".v return " + each, "{v: " + whole(q + ".v") + ", ch: flatten(" + q + ".ch), s: null}"))), NESTED, Units.none(), node.get("type"));
    }

    private Val filter(JsonNode node, Env env) {
        known(node, "list", "binder", "condition");
        String l = var("l"), e = var("e"), q = var("q"), all = var("a"), x = var("x");
        Val list = effect(node.get("list"), env);
        String rows = "for " + e + " in " + l + ".v return " + bind(x, effect(node.get("condition"), env.binding(node.get("binder").asText(), inside(e, list.type().get("element")))).code(),
                "{e: " + e + ", v: " + x + ".v, ch: " + x + ".ch, s: " + x + ".s}");
        return list.as(bind(l, list.code(), after(l, bind(all, rows, bind(q, "f_each(" + all + ")", "{v: if " + q + ".s != null then null else " + all + "[item.v = true].e, ch: " + q + ".ch, s: " + q + ".s}")))));
    }

    /** a call: every argument, and the body where none is empty (ch. 10.2) */
    private Val invoke(JsonNode node, Env env) {
        known(node, "function", "arguments");
        List<String> names = new ArrayList<>(), codes = new ArrayList<>();
        List<Val> arguments = new ArrayList<>();
        for (JsonNode a : node.get("arguments")) {
            String x = var("x");
            Val v = effect(a, env);
            names.add(x);
            codes.add(v.code());
            arguments.add(new Val(x + ".v", v.rep(), v.unit(), node.get("function").get("parameters").get(arguments.size()).get("datatype")));
        }
        Val body = effect(node.get("function").get("body"), closed(env, node.get("function"), arguments));
        if (names.isEmpty()) return body;
        String deposits = "concatenate(" + String.join(", ", names.stream().map(n -> n + ".ch").toList()) + ", [])";
        String code = "if " + String.join(" or ", names.stream().map(n -> n + ".v = null").toList()) + " then {v: null, ch: " + deposits + ", s: null} else f_then(" + deposits + ", " + body.code() + ")";
        for (int i = names.size() - 1; i >= 0; i--) code = bind(names.get(i), codes.get(i), "if " + names.get(i) + ".s != null then " + stopped(names, i) + " else " + code);
        return body.as(code);
    }

    /** the record that ends a Let, with what the records before it deposit */
    private static String stopped(List<String> names, int i) {
        return i == 0 ? names.get(0) : "f_then(concatenate(" + String.join(", ", names.subList(0, i).stream().map(n -> n + ".ch").toList()) + ", []), " + names.get(i) + ")";
    }

    private static String changed(String x, Val from, Val to) { return to.code().equals(x + ".v") ? from.code() : bind(x, from.code(), "{v: " + to.code() + ", ch: " + x + ".ch, s: " + x + ".s}"); }

    /** a node that evaluates all its operands, in their order: each that can stop, deposit or end a Let goes before the node */
    private Val strict(JsonNode node, Env env, boolean condition) {
        if (node(node).equals("Rounding") && node.get("base").path("op").asText().equals("power")) return roundedPower(node, env);
        ObjectNode rest = node.deepCopy();
        List<String[]> slots = new ArrayList<>();
        for (String k : List.of("left", "right", "base", "minimum", "maximum", "operand", "date", "arguments", "emptyFallback", "list", "argument", "elements", "fields", "parts"))
            if (node.path(k).isArray()) for (int i = 0; i < node.get(k).size(); i++) slots.add(new String[] {k, String.valueOf(i)});
            else if (node.has(k)) slots.add(new String[] {k, null});
        List<String> names = new ArrayList<>(), codes = new ArrayList<>();
        Env inner = env;
        for (String[] slot : slots) {
            JsonNode child = slot[1] == null ? node.get(slot[0]) : node.get(slot[0]).get(Integer.parseInt(slot[1]));
            String at = slot[0].equals("fields") ? "value" : slot[0].equals("parts") ? "expr" : null;
            if (at != null) child = child.path(at);
            if (!needs(child, env) && !divides(child) && !holds(child, FAULTY)) continue;
            String x = var("x");
            Val v = effect(child, env);
            names.add(x);
            codes.add(v.code());
            inner = inner.binding("\0" + x, v.as(x + ".v"));
            ObjectNode ref = rest.objectNode().put("node", "BinderRef").put("name", "\0" + x);
            if (at != null) {
                ObjectNode place = (ObjectNode) rest.get(slot[0]).get(Integer.parseInt(slot[1]));
                place.set(at, ref);
                if (at.equals("expr") && v.number()) place.put("decimals", bound(child, env));
            }
            else if (slot[1] == null) rest.set(slot[0], ref);
            else ((ArrayNode) rest.get(slot[0])).set(Integer.parseInt(slot[1]), ref);
        }
        if (names.isEmpty() || needs(rest, inner)) throw DmnCode.BINDER.refuse("a name inside " + node(node));
        Val x = condition ? new Val(cond(rest, inner), BOOL) : expr(rest, inner);
        String deposits = names.stream().map(n -> n + ".ch").collect(Collectors.joining(", ", "concatenate(", ", " + (condition ? conditionDeposit(rest, inner) : deposit(rest, inner)) + ")"));
        String code = "{v: " + x.code() + ", ch: " + deposits + ", s: null}";
        for (int i = names.size() - 1; i >= 0; i--) {
            code = bind(names.get(i), codes.get(i), "if " + names.get(i) + ".s != null then " + stopped(names, i) + " else " + code);
        }
        return x.as(code);
    }

    /** a root has no exact value, so it is evaluated together with its rounding: only its base goes before them */
    private Val roundedPower(JsonNode node, Env env) {
        String b = var("x");
        Val base = effect(node.get("base").get("left"), env);
        ObjectNode rest = node.deepCopy();
        ((ObjectNode) rest.get("base")).putObject("left").put("node", "BinderRef").put("name", "\0" + b);
        Env inner = env.binding("\0" + b, base.as(b + ".v"));
        Val x = expr(rest, inner);
        return x.as(bind(b, base.code(), "if " + b + ".s != null then " + b + " else {v: " + x.code() + ", ch: concatenate(" + b + ".ch, " + deposit(rest, inner) + "), s: null}"));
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
        Env member = env.element(e, r.type());
        JsonNode arg = node.get("arguments").get(0);
        Val x = needs(arg, member) ? effect(arg, member) : contributor(kind, arg, member);
        if (!needs(arg, member)) x = new Val("{v: " + x.code() + ", ch: " + deposit(arg, member) + ", s: null}", x.rep(), x.unit());
        String f = var("f");
        Val fallback = node.has("emptyFallback") ? effect(node.get("emptyFallback"), env) : null;
        Val out = reduce(kind, rows + "[item.v != null].v", x.rep(), x.unit(), fallback == null ? null : new Val(f + ".v", fallback.rep(), fallback.unit()));
        String end = "{v: " + out.code() + ", ch: [], s: null}";
        if (fallback != null) end = bind(f, fallback.code(), "if " + f + ".s != null then " + f + " else f_then(" + f + ".ch, " + end + ")");
        return new Val(bind(es, contributors(node, env, e), stop + bind(rows, "for " + e + " in " + es + ".v return " + x.code(), bind(q, "f_each(" + rows + ")",
                "if " + q + ".s != null then {v: null, ch: " + q + ".ch, s: " + q + ".s} else f_then(" + q + ".ch, " + end + ")")) + ")"), out.rep(), out.unit());
    }

    // ---- folds
    static boolean ranged(JsonNode node) { return node.has("sourceRole") || node.has("sourcePath"); }

    /** the range of a fold, before its filter */
    private Range range(JsonNode node, Env env) { return range(node, env, false, null); }

    static List<JsonNode> steps(JsonNode node) {
        List<JsonNode> steps = new ArrayList<>();
        if (node.has("sourceRole")) steps.add(node.get("sourceRole"));
        else node.get("sourcePath").forEach(steps::add);
        return steps;
    }

    Range range(JsonNode node, Env env, boolean order, String element) {
        List<JsonNode> steps = steps(node);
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
            Val x = contributor(kind, args.get(0), inner);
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

    /** what a member adds to a fold; in a value without time a timeline collapses to its total first (ch. 3.6) */
    private Val contributor(String kind, JsonNode arg, Env env) {
        if (env.period() != null || !node(arg).equals("AttributeReference")) return expr(arg, env);
        Attr m = locate(arg, env);
        if (!m.decl().has("timeline")) return expr(arg, env);
        if (Set.of("total", "sum").contains(kind)) return collapse(m, timeline(m));
        // no moment of the timeline is the one to rank or to count (ch. 3.12)
        return new Val("assert(null, false, " + lit("EF-021 " + m.key().name()) + ")", rep(m.decl().get("datatype")), Units.of(m.decl().get("datatype")));
    }

    /** the grid of a timeline: its granularity and the day its periods start from as a FEEL text, null on the calendar (ch. 3.2) */
    record Grid(String granularity, String start) {}

    Grid grid(JsonNode facet) {
        if (facet.path("count").asInt(1) != 1) throw DmnCode.TIMELINE_GRID.refuse(null);
        if (facet.has("timelineName") && model.variable(facet.get("timelineName").asText())) throw DmnCode.START_POINT.refuse(facet.get("timelineName").asText());
        String start = facet.path("fixedStart").asText(null); // a day and a month give the same walls from any year that has the day
        return new Grid(facet.get("granularity").asText(), start == null ? null : lit(start.startsWith("--") ? "2000" + start.substring(1) : start));
    }

    /** how a span is measured: the position of a day as a whole number of 1/den units, the constant to the unit that is left, and that unit */
    private record Measure(Function<String, String> position, int den, Fraction factor, TreeMap<Units.Atom, Integer> unit) {}

    private static Measure periods(String granularity, String start, Fraction factor, TreeMap<Units.Atom, Integer> unit) {
        if (granularity.equals("day")) return new Measure(s -> "f_pday(" + s + ")", 1, factor, unit);
        if (granularity.equals("week")) return new Measure(s -> "f_pday(" + s + ")", 7, factor, unit);
        // a common multiple of the lengths a period can have in days
        int k = granularity.equals("month") ? 1 : granularity.equals("quarter") ? 3 : 12, den = k == 1 ? 377580 : k == 3 ? 33529860 : 133590;
        if (start == null && k != 3) return new Measure(s -> (k == 1 ? "f_pmonth(" : "f_pyear(") + s + ")", den, factor, unit);
        String from = start == null ? "\"2000-01-01\"" : start;
        return new Measure(s -> "f_pwall(" + s + ", " + k + ", " + from + ", " + den + ")", den, factor, unit);
    }

    private static String granularity(Units.Atom a) {
        try {
            Step s = calendar(a.abbreviation(), a.abbreviation());
            return s.days() ? s.count() == 1 ? "day" : "week" : s.count() == 1 ? "month" : s.count() == 3 ? "quarter" : "year";
        } catch (Refusal r) {
            return "";
        }
    }

    /** the length of a span on the grid of a member; where its value is per unit of time, in that unit, which it cancels (ch. 3.6) */
    private Measure measure(Attr m) {
        Grid g = grid(m.decl().get("timeline"));
        TreeMap<Units.Atom, Integer> unit = Units.of(m.decl().get("datatype"));
        List<Units.Atom> below = unit.entrySet().stream().filter(e -> e.getValue() < 0).map(Map.Entry::getKey).toList();
        if (below.isEmpty()) return periods(g.granularity(), g.start(), Fraction.ONE, unit);
        List<Units.Atom> own = model.units().stream().filter(a -> granularity(a).equals(g.granularity())).toList();
        if (own.isEmpty() || own.stream().map(Units.Atom::unitClass).distinct().count() > 1) throw DmnCode.TOTAL.refuse("in a document without one unit for a " + g.granularity());
        for (Units.Atom a : below)
            if (a.unitClass().equals(own.get(0).unitClass())) return periods(g.granularity(), g.start(), own.get(0).factor().over(a.factor()), raised(unit, a));
        for (Units.Atom a : below)
            if (!granularity(a).isEmpty()) return periods(granularity(a), null, Fraction.ONE, raised(unit, a));
        throw DmnCode.TOTAL.refuse("of a unit that no period measures");
    }

    private static TreeMap<Units.Atom, Integer> raised(TreeMap<Units.Atom, Integer> unit, Units.Atom a) {
        if (unit.merge(a, 1, Integer::sum) == 0) unit.remove(a);
        return unit;
    }

    private static final String OPEN = "assert(0, false, \"EF-036 a total over an open period\")";

    private Val measured(Measure m, String sum, boolean rat) {
        if (rat) return scale(new Val(sum, RAT, m.unit()), Fraction.of(1, m.den()).times(m.factor()));
        return scale(m.den() == 1 ? new Val(sum, DEC, m.unit()) : new Val("{n: " + sum + ", d: " + m.den() + "}", RAT, m.unit()), m.factor());
    }

    private static String part(boolean rat, String v, String length) {
        return rat ? "(if " + v + ".n = 0 then {n: 0, d: 1} else {n: f_x(" + v + ".n * " + length + "), d: " + v + ".d})" : "(if " + v + " = 0 then 0 else f_x(" + v + " * " + length + "))";
    }

    /** the sum over the segments {a, b, w} of a member of value times length; an absent timeline and an empty segment add 0 */
    private Val collapse(Attr m, String segments) {
        Measure x = measure(m);
        Val.Rep rep = rep(m.decl().get("datatype"));
        if (rep != DEC && rep != RAT) throw DmnCode.TOTAL.refuse("over " + rep);
        boolean rat = rep == RAT;
        String s = var("s"), v = var("v"), z = rat ? "f_rz(" : "f_z(";
        String length = "(if " + s + ".a = \"\" or " + s + ".b = \"~\" then " + OPEN + " else " + x.position().apply(s + ".b") + " - " + x.position().apply(s + ".a") + ")";
        return measured(x, z + (rat ? "f_rsum(" : "f_sum(") + "for " + s + " in " + segments + " return " + bind(v, z + raw(s + ".w", rep) + ")", part(rat, v, length)) + "))", rat);
    }

    /** the one period that the case gives of a subject's own timeline: that of the evaluation date (ch. 3.6) */
    private String period(Attr m) {
        Grid g = grid(m.decl().get("timeline"));
        String name = m.key().name(), today = "asOfDate", x = var("x"), from, to;
        if (g.granularity().equals("week") && g.start() != null) {
            from = "f_dplus(" + g.start() + ", 7 * floor((date(" + today + ") - date(" + g.start() + ")).days / 7, 0), \"P1D\")";
            to = "f_dplus(" + from + ", 7, \"P1D\")";
        } else {
            int k = switch (g.granularity()) { case "month" -> 1; case "quarter" -> 3; case "year" -> 12; default -> 0; };
            if (k == 0 || k == 3 && g.start() == null) throw DmnCode.TOTAL.refuse("over the period of a calendar " + g.granularity());
            from = "f_bs(" + today + ", " + k + ", " + g.start() + ")";
            to = "f_bn(" + today + ", " + k + ", " + g.start() + ")";
        }
        return "(if asOfDate = null then assert([], false, " + lit("EF-043 " + name) + ") else flatten(for " + x + " in [f_in(" + m.label() + ", " + lit(name) + ")] return if " + x + " = null then [] else if " + x
                + ".timeline != null then assert([], false, " + lit("EF-042 " + name) + ") else {a: " + from + ", b: " + to + ", w: get value(" + x + ", " + lit(field(m.decl().get("datatype"))) + ")}))";
    }

    /** the subject's own total over time (ch. 3.6): value times length, under a clip per period of the cut set */
    private Val total(JsonNode node, Env env) {
        JsonNode arg = node.get("arguments").get(0), when = node.get("filter");
        if (!node(arg).equals("AttributeReference")) throw DmnCode.TOTAL.refuse("of a compound value");
        Attr m = locate(arg, env);
        if (!m.decl().has("timeline")) throw DmnCode.TOTAL.refuse("of a value without time");
        if (when == null) return collapse(m, derived.contains(m.key()) ? timeline(m) : period(m));
        Measure x = measure(m);
        String k = var("k"), cs = var("cs"), p = cs + "[" + k + "]", v = var("v");
        Env at = env.during(p);
        boolean rat = rep(m.decl().get("datatype")) == RAT;
        List<String> cut = new ArrayList<>();
        cuts(arg, env, cut);
        cuts(when, env, cut);
        String value = "(if " + cond(when, at) + " then " + (rat ? "f_rz(" : "f_z(") + expr(arg, at).code() + ") else " + (rat ? "{n: 0, d: 1}" : "0") + ")";
        String length = "(if " + p + " = \"\" or " + k + " = count(" + cs + ") then " + OPEN + " else " + x.position().apply(cs + "[" + k + " + 1]") + " - " + x.position().apply(p) + ")";
        return measured(x, bind(cs, "f_cuts(concatenate(" + String.join(", ", cut) + "))", (rat ? "f_rsum(" : "f_sum(") + "for " + k + " in 1..count(" + cs + ") return " + bind(v, value, part(rat, v, length)) + ")"), rat);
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
            case "Regelversie": { // whether the channel holds a fact of the rule (ch. 5.6)
                known(node, "regel", "inconsistent");
                return "(count(" + facts(node.get("regel").asText()) + ") > 0)";
            }
            case "Unresolved": return "assert(false, false, \"EF-019 an unresolved part of the source is reached\")";
            default: throw DmnCode.CONDITION.refuse(node(node));
        }
    }

    /** the rows that a consistency or uniqueness rule puts on the channel */
    abstract String facts(String rule);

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
        if (day != null && !node(node.get("operand")).equals("BoundDay")) return "assert(false, false, \"EF-022 a day kind of another day than the bound one\")";
        if (day == null) throw DmnCode.PREDICATE.refuse("dayKind of another day");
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

    Check check(JsonNode node, Env env) {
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
            case "Let", "Match", "Fold", "MapList", "FilterList", "Invoke": return effect(node, env).code() + ".ch";
            case "FieldAccess": return deposit(node.get("base"), env);
            case "ListLength": return deposit(node.get("list"), env);
            case "Construct": return deposit(node.get("argument"), env);
            case "ListLiteral", "StructLiteral", "TextComposition": {
                List<String> all = new ArrayList<>(List.of("[]"));
                for (JsonNode x : node.path("elements")) all.add(deposit(x, env));
                for (JsonNode x : node.path("fields")) all.add(deposit(x.get("value"), env));
                for (JsonNode x : node.path("parts")) if (x.has("expr")) all.add(deposit(x.get("expr"), env));
                return "concatenate(" + String.join(", ", all) + ")";
            }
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
