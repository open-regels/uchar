package dev.uchar.alefsmi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An SMI export of ALEF (smiVersion 1.0) as a RegelSpraak source for frontends/regelspraak. ALEF writes the text of a
 * rule with marks for its forms and references, so the differences between the two dialects are translated on that tree,
 * never by a search through the text. A concept that is not known here is refused by name.
 */
public final class Smi {
    /** concepts without a meaning for the rules */
    private static final Set<String> SKIPPED = Set.of("Witruimte", "Commentaar", "Koptekst", "BaseCommentAttribute");
    /** the message definitions of a service; the case input of uchar takes their place */
    private static final Set<String> MESSAGES = Set.of("Service", "Invoerberichtmapping", "Uitvoerberichtmapping", "Enumeratiemapping");
    /** a bundle names rule groups for a service or a test, and holds no rules */
    private static final String BUNDLE = "RegelgroepBundel";
    private static final Pattern NUMERIC = Pattern.compile("(?:Numeriek|Percentage) ?\\((.*?)(?: in [^)]*)?\\)( voor elke? \\w+)?");
    private static final Map<String, String> UNITS = Map.of("€", "Munt", "dg", "Tijd", "wk", "Tijd", "mnd", "Tijd", "kw", "Tijd", "jr", "Tijd", "u", "Tijd", "minuut", "Tijd", "s", "Tijd", "ms", "Tijd");
    private static final Map<String, String> DECLARED = new LinkedHashMap<>();

    static {
        DECLARED.put("€", "de euro (mv: euros) EUR €");
        DECLARED.put("ms", "de milliseconde (mv: milliseconden) ms");
        DECLARED.put("s", "de seconde (mv: seconden) s");
        DECLARED.put("minuut", "de minuut (mv: minuten) minuut");
        DECLARED.put("u", "het uur (mv: uren) u");
        DECLARED.put("dg", "de dag (mv: dagen) dg");
        DECLARED.put("wk", "de week (mv: weken) wk");
        DECLARED.put("mnd", "de maand (mv: maanden) mnd");
        DECLARED.put("kw", "het kwartaal (mv: kwartalen) kw");
        DECLARED.put("jr", "het jaar (mv: jaren) jr");
    }

    private final JsonNode export;
    private final Map<String, String> periods;
    private final Map<String, JsonNode> nodes = new HashMap<>();
    private final Names names = new Names();
    private final Set<String> units = new TreeSet<>(), usedPeriods = new LinkedHashSet<>();
    private final Map<String, String> types = new LinkedHashMap<>();
    /** parameters with a percentage per unit of time ("%/jr"), by id: their value stays that of ALEF */
    private final Set<String> rates = new LinkedHashSet<>();
    private final ObjectNode rules = new ObjectMapper().createObjectNode();
    private final List<JsonNode> roots = new ArrayList<>();
    private final Integer year;
    /** ids of the concepts in the chosen models */
    private final Set<String> chosen = new LinkedHashSet<>();
    /** the plural in which the rules write a name whose declaration gives none, by id */
    private final Map<String, String> plurals = new LinkedHashMap<>();
    /** the units that the export declares itself, by abbreviation */
    private final Set<String> ownUnits = new TreeSet<>();
    /** the rule versions that hold in no part of the chosen year */
    private final ArrayNode leftOut = new ObjectMapper().createArrayNode();
    /** per attribute "type.name" the names of its dimensions, where the export does not tell them */
    private final Map<String, String> dimensions;
    private final Set<String> usedDimensions = new LinkedHashSet<>();
    /** per object type the extensions that add members to it */
    private final Map<String, List<JsonNode>> extensions = new LinkedHashMap<>();
    private final ArrayNode parameterSets = new ObjectMapper().createArrayNode();
    /** per object type the characteristics that a condition over two relations needs, which uchar reads over one */
    private final Map<String, List<String>> auxiliaries = new LinkedHashMap<>();
    private boolean leapDay, timed;

    public Smi(JsonNode export, Map<String, String> periods) { this(export, periods, Map.of(), Set.of(), null); }

    /**
     * @param periods per characteristic "type.name" the granularity (dag, week, maand, kwartaal, jaar) or "geen"
     * @param dimensions per attribute "type.name" the names of its dimensions, with a comma between them
     * @param models the names of the models to translate; empty for the whole export
     * @param year the calculation year; a rule version that holds in no part of it is left out. Null keeps them all
     */
    public Smi(JsonNode export, Map<String, String> periods, Map<String, String> dimensions, Set<String> models, Integer year) {
        if (!export.path("smiVersion").asText().equals("1.0")) throw new SmiRefusal("no SMI export of version 1.0 but '" + export.path("smiVersion").asText() + "'");
        this.export = export;
        this.periods = periods;
        this.dimensions = dimensions;
        this.year = year;
        index(export, nodes);
        Set<String> open = new TreeSet<>(models);
        for (JsonNode r : export.path("rootnodes")) {
            String model = r.path("locatie").path("model").asText();
            open.remove(model);
            if (models.isEmpty() || models.contains(model)) roots.add(r);
        }
        if (!open.isEmpty()) throw new SmiRefusal("no model in the export: " + String.join(", ", open));
        Map<String, JsonNode> inside = new HashMap<>();
        for (JsonNode r : roots) index(r, inside);
        chosen.addAll(inside.keySet());
    }

    private static void index(JsonNode n, Map<String, JsonNode> into) {
        if (n.path("id").isTextual()) into.putIfAbsent(n.get("id").asText(), n);
        for (JsonNode x : n) index(x, into);
    }

    private static String concept(JsonNode n) { return n.path("concept").asText(); }

    private static String name(JsonNode n) { return n.path("presentation").asText().trim(); }

    private static SmiRefusal unknown(JsonNode n) { return new SmiRefusal("a " + concept(n) + " is not translated: '" + name(n) + "'"); }

    /** the RegelSpraak source */
    public String source() {
        List<JsonNode> groups = new ArrayList<>(), models = new ArrayList<>(), sets = new ArrayList<>();
        for (JsonNode r : roots)
            switch (concept(r)) {
                case "ObjectModel" -> models.add(r);
                case "Regelgroep" -> groups.add(r);
                case "Parameterset" -> { if (holds(r)) sets.add(r); else leftOut.add(name(r) + " (geldig " + validity(r) + ")"); }
                default -> { if (!MESSAGES.contains(concept(r)) && !concept(r).equals(BUNDLE)) throw unknown(r); }
            }
        StringBuilder declarations = new StringBuilder(), text = new StringBuilder();
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) if (concept(e).equals("ObjectType")) types.put(name(e).toLowerCase(), Names.type(name(e)));
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) if (concept(e).equals("ObjectExtensie")) extensions.computeIfAbsent(e.path("base").path("$ref").asText(), k -> new ArrayList<>()).add(e);
        for (String base : extensions.keySet()) if (!chosen.contains(base)) throw new SmiRefusal("an extension of an object type of another model: '" + name(nodes.getOrDefault(base, export)) + "'");
        askPeriods(models);
        for (JsonNode g : groups) for (JsonNode r : g.path("inhoud")) for (JsonNode v : r.path("versies")) if (holds(v)) for (JsonNode l : v.findValues("linguistics")) plurals(l);
        // a unit is read before the declarations that use it
        StringBuilder systems = new StringBuilder();
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) if (concept(e).equals("EenheidSysteem")) unitSystem(e, systems);
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) declaration(e, declarations);
        for (JsonNode set : sets) parameters(set);
        for (String p : periods.keySet()) if (!usedPeriods.contains(p)) throw new SmiRefusal("no characteristic '" + p + "' in the export");
        for (String d : dimensions.keySet()) if (!usedDimensions.contains(d)) throw new SmiRefusal("no attribute with a dimension '" + d + "' in the export");
        for (JsonNode g : groups) {
            if (g.path("recursief").asBoolean()) throw new SmiRefusal("a recursive Regelgroep is not translated: '" + name(g) + "'");
            for (JsonNode r : g.path("inhoud")) rule(r, text);
        }
        auxiliaries.forEach((type, names) -> {
            Matcher head = Pattern.compile("(?m)^Objecttype (?:(?:de|het) )?" + Pattern.quote(type) + "(?: \\(.*)?\n").matcher(declarations);
            if (!head.find()) throw new SmiRefusal("no object type '" + type + "' for an auxiliary characteristic");
            for (String n : names.reversed()) declarations.insert(head.end(), "    is " + n + " kenmerk (bijvoeglijk);\n");
        });
        if (leapDay) {
            declarations.insert(0, "Dagsoort de schrikkeldag (mv: schrikkeldagen);\n\n");
            text.append("""
                    Regel schrikkeldag
                        geldig altijd
                            Een dag is een schrikkeldag
                            indien er aan alle volgende voorwaarden wordt voldaan:
                            - de maand uit de dag gelijk is aan 2
                            - de dag uit de dag gelijk is aan 29.

                    """);
        }
        StringBuilder out = new StringBuilder();
        for (String system : List.of("Munt", "Tijd")) {
            List<String> used = DECLARED.keySet().stream().filter(u -> units.contains(u) && UNITS.get(u).equals(system)).toList();
            if (used.isEmpty()) continue;
            out.append("Eenheidsysteem ").append(system).append("\n");
            for (String u : used) out.append("    ").append(DECLARED.get(u)).append("\n");
            out.append("\n");
        }
        return out.append(systems).append(declarations).append(text).toString().stripTrailing() + "\n";
    }

    /** what a reader needs to go from a uchar result back to ALEF: the id per rule, and the names that were joined */
    public JsonNode names() {
        ObjectNode out = new ObjectMapper().createObjectNode();
        out.put("alefVersion", export.path("alefVersion").asText());
        out.set("rules", rules);
        if (year != null) {
            out.put("calculationYear", year);
            out.set("leftOut", leftOut);
        }
        ObjectNode n = out.putObject("names");
        names.joined.forEach(n::put);
        return out;
    }

    /** the values that the parameter sets give, per set in the form of a case */
    public JsonNode parameterSets() { return parameterSets; }

    // ---- declarations
    /** The export does not say whether a characteristic changes over time, so in a model with time it must be told. */
    private void askPeriods(List<JsonNode> models) {
        timed = roots.stream().anyMatch(r -> r.toString().contains(" voor elk")) || chosen.stream().anyMatch(i -> concept(nodes.get(i)).equals("Periode"));
        if (!timed) return;
        List<String> open = new ArrayList<>();
        for (JsonNode m : models)
            for (JsonNode t : m.path("elem"))
                if (concept(t).equals("ObjectType")) for (JsonNode k : members(t))
                    if (concept(k).equals("Kenmerk") && !periods.containsKey(name(t) + "." + name(k))) open.add(name(t) + "." + name(k));
        if (!open.isEmpty()) throw new SmiRefusal("the export does not say whether these characteristics change over time; tell it with --kenmerk <name>=<dag|week|maand|kwartaal|jaar|geen>: " + String.join(", ", open));
    }

    /** the members of an object type, with those that its extensions add; two of one name would be one in uchar */
    private List<JsonNode> members(JsonNode type) {
        List<JsonNode> out = new ArrayList<>();
        type.path("elem").forEach(out::add);
        for (JsonNode x : extensions.getOrDefault(type.path("id").asText(), List.of())) x.path("elem").forEach(out::add);
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode m : out) if (!SKIPPED.contains(concept(m)) && !seen.add(name(m).toLowerCase())) throw new SmiRefusal("'" + name(m) + "' stands twice on the object type '" + name(type) + "' and its extensions");
        return out;
    }

    /** The values of a parameter set, as the parameters of a case: uchar has no place for them in a model. */
    private void parameters(JsonNode set) {
        ObjectNode out = parameterSets.addObject();
        out.put("name", name(set));
        boolean always = set.path("geldigheid").path("altijdGeldig").asBoolean();
        ObjectNode bounds = new ObjectMapper().createObjectNode();
        validity(set); // refuses a set without a date
        if (!always && from(set.get("geldigheid")) != null) bounds.put("from", from(set.get("geldigheid")).toString());
        if (!always && to(set.get("geldigheid")) != null) bounds.put("to", to(set.get("geldigheid")).toString());
        out.setAll(bounds);
        ObjectNode values = out.putObject("parameters");
        for (JsonNode a : set.path("toekenningen")) {
            JsonNode p = nodes.get(a.path("parameter").path("$ref").asText());
            if (p == null || !concept(p).equals("Parameter") || !chosen.contains(p.path("id").asText())) throw new SmiRefusal("a value for a parameter that is not in the chosen models, in the Parameterset '" + name(set) + "'");
            if (values.has(name(p))) throw new SmiRefusal("two values for the parameter '" + name(p) + "' in the Parameterset '" + name(set) + "'");
            ObjectNode value = value(p, a.path("waarde").asText());
            // a parameter that changes over time gets its value for the time of the set
            if (name(p.get("datatype")).contains(" voor elk")) values.putObject(name(p)).putArray("timeline").add(((ObjectNode) bounds.deepCopy()).set("value", value));
            else values.set(name(p), value);
        }
    }

    private ObjectNode value(JsonNode parameter, String s) {
        ObjectNode out = new ObjectMapper().createObjectNode();
        JsonNode type = resolved(parameter.get("datatype"));
        Matcher date = Pattern.compile("(\\d{2})-(\\d{2})-(\\d{4})(?: (\\d{2}:\\d{2}:\\d{2})\\.(\\d{1,3})0*)?").matcher(s);
        switch (concept(type)) {
            case "TekstType": return out.put("text", s);
            case "BooleanType": if (s.matches("waar|onwaar")) return out.put("boolean", s.equals("waar")); break;
            case "NumeriekType", "PercentageType":
                String n = s.replaceFirst("%$", "").replace(',', '.');
                if (n.matches("-?\\d+(\\.\\d+)?|-?\\d+/[1-9]\\d*")) return out.put("number", n);
                break;
            case "EnumeratieType": for (JsonNode w : type.path("waarde")) if (name(w).equals(s)) return out.put("enumeration", s); break;
            case "DatumTijdType":
                if (!date.matches() || (date.group(4) != null) == type.path("granulariteit").asText().equals("dag")) break;
                String day = date.group(3) + "-" + date.group(2) + "-" + date.group(1);
                return date.group(4) == null ? out.put("date", day) : out.put("dateTime", day + "T" + date.group(4) + "." + (date.group(5) + "00").substring(0, 3));
            default: break;
        }
        throw new SmiRefusal("the value '" + s + "' of the parameter '" + name(parameter) + "' is not translated");
    }

    private void declaration(JsonNode e, StringBuilder out) {
        switch (concept(e)) {
            case "EenheidSysteem" -> {} // stands above all
            case "Domein" -> { // written out where it is used, but for an enumeration
                if (concept(e.path("datatype")).equals("EnumeratieType")) enumeration(e, out);
            }
            case "Dimensie" -> dimension(e, out);
            case "ObjectExtensie" -> {} // stands with its object type
            case "FeitType" -> factType(e, out);
            case "Parameter" -> {
                JsonNode dt = resolved(e.get("datatype"));
                if (concept(dt).equals("PercentageType") && e.get("datatype").path("eenheid").asText(dt.path("eenheid").asText()).startsWith("%/")) rates.add(e.get("id").asText());
                out.append("Parameter ").append(article(e)).append(names.member(name(e))).append(" : ").append(datatype(e.get("datatype"), rates.contains(e.get("id").asText()))).append(";\n\n");
            }
            case "ObjectType" -> {
                String plural = e.path("meervoudsvorm").asText();
                out.append("Objecttype ").append(article(e)).append(Names.type(name(e))).append(plural.isEmpty() ? "" : " (mv: " + Names.type(plural) + ")").append(e.path("bezield").asBoolean() ? " (bezield)" : "").append("\n");
                for (JsonNode m : members(e))
                    switch (concept(m)) {
                        case "Attribuut" -> out.append("    ").append(article(m)).append(names.own(name(m))).append(plural(m)).append(" ").append(attributeType(name(e) + "." + name(m), m.get("datatype"))).append(";\n");
                        case "Kenmerk" -> characteristic(name(e) + "." + name(m), m, out);
                        default -> { if (!SKIPPED.contains(concept(m))) throw unknown(m); }
                    }
                out.append("\n");
            }
            default -> { if (!SKIPPED.contains(concept(e))) throw unknown(e); }
        }
    }

    private void enumeration(JsonNode domain, StringBuilder out) {
        out.append("Domein ").append(domain(domain)).append(" is van het type Enumeratie\n");
        for (JsonNode v : domain.path("datatype").path("waarde")) {
            if (name(v).contains("'")) throw new SmiRefusal("a value of an enumeration with a quote in it: '" + name(v) + "'");
            out.append("    '").append(name(v)).append("'\n");
        }
        out.append("\n");
    }

    private String domain(JsonNode domain) {
        if (!chosen.contains(domain.path("id").asText())) throw new SmiRefusal("an enumeration of another model: '" + name(domain) + "'");
        return Names.capital(names.member(name(domain)));
    }

    private void dimension(JsonNode d, StringBuilder out) {
        String preposition = d.path("voorzetsel").asText(), plural = d.path("meervoudsvorm").asText().trim();
        boolean before = d.path("attributief").asBoolean();
        if (plural.isEmpty() || !before && !Set.of("van", "in", "voor", "over", "op", "bij", "uit").contains(preposition))
            throw new SmiRefusal("a Dimensie without a plural or a preposition: '" + name(d) + "'");
        out.append("Dimensie ").append(article(d)).append(names.member(name(d))).append(", bestaande uit de ").append(names.member(plural))
                .append(before ? " (voor het attribuut zonder voorzetsel):\n" : " (na het attribuut met voorzetsel " + preposition + "):\n");
        int i = 0;
        for (JsonNode l : d.path("labels")) {
            if (l.path("index").asInt() != ++i) throw new SmiRefusal("the labels of the Dimensie '" + name(d) + "' are not in the order of their index");
            out.append("    ").append(i).append(". ").append(name(l)).append("\n");
        }
        out.append("\n");
    }

    /** the datatype of an attribute, which alone can have dimensions */
    private String attributeType(String key, JsonNode dt) {
        if (!concept(dt).equals("GedimensioneerdType")) return datatype(dt, false);
        String inner = datatype(dt.get("datatype"), false), period = "";
        Matcher m = Pattern.compile("( voor elke? \\w+)$").matcher(inner);
        if (m.find()) {
            period = m.group(1);
            inner = inner.substring(0, m.start());
        }
        return inner + " gedimensioneerd met " + String.join(" en ", dimensionsOf(key, dt)) + period;
    }

    /** An attribute refers to its dimension by a node that the export does not hold. One dimension is that dimension; of several it must be told. */
    private List<String> dimensionsOf(String key, JsonNode dt) {
        Map<String, String> known = new LinkedHashMap<>();
        for (String id : chosen) if (concept(nodes.get(id)).equals("Dimensie")) known.put(name(nodes.get(id)), names.member(name(nodes.get(id))));
        int count = dt.path("dimensies").size();
        List<String> told;
        if (dimensions.containsKey(key)) {
            usedDimensions.add(key);
            told = List.of(dimensions.get(key).split(","));
        } else if (known.size() == 1 && count == 1) told = List.copyOf(known.keySet());
        else throw new SmiRefusal("the export does not say which of its dimensions '" + key + "' has; tell it with --dimensie " + key + "=<name>[,<name>]: " + String.join(", ", known.keySet()));
        if (told.size() != count || !known.keySet().containsAll(told) || Set.copyOf(told).size() != count)
            throw new SmiRefusal("'" + key + "' has " + count + " of the dimensions " + String.join(", ", known.keySet()) + ", not '" + String.join(",", told) + "'");
        return told.stream().map(known::get).toList();
    }

    private void unitSystem(JsonNode e, StringBuilder out) {
        out.append("Eenheidsysteem ").append(name(e)).append("\n");
        for (JsonNode u : e.path("eenheid")) {
            if (!concept(u).equals("BasisEenheid")) throw unknown(u);
            String a = u.path("afkorting").asText();
            if (UNITS.containsKey(a) || !ownUnits.add(a)) throw new SmiRefusal("the unit '" + a + "' is declared twice");
            String plural = u.path("meervoudsvorm").asText();
            out.append("    ").append(article(u)).append(name(u)).append(plural.isEmpty() ? "" : " (mv: " + plural + ")").append(" ").append(a).append("\n");
        }
        out.append("\n");
    }

    private String plural(JsonNode n) {
        String p = n.path("meervoudsvorm").asText(plurals.getOrDefault(n.path("id").asText(), "")).trim();
        return p.isEmpty() || p.equalsIgnoreCase(name(n)) ? "" : " (mv: " + names.own(p) + ")";
    }

    /** a relation; "single" says that an object on the other side has at most one object in this role */
    private void factType(JsonNode f, StringBuilder out) {
        JsonNode roles = f.path("rollen");
        if (roles.size() != 2) throw new SmiRefusal("a FeitType without two roles is not translated: '" + name(f) + "'");
        out.append("Feittype ").append(names.factType(name(f))).append("\n");
        for (JsonNode r : roles) {
            JsonNode type = nodes.get(r.path("objecttype").path("$ref").asText());
            if (type == null || !types.containsKey(name(type).toLowerCase())) throw new SmiRefusal("the role '" + name(r) + "' of an object type that is not in the export");
            out.append("    ").append(article(r)).append(names.own(name(r))).append(plural(r)).append(" ").append(types.get(name(type).toLowerCase())).append("\n");
        }
        // the side of which there is one comes first
        int first = roles.get(0).path("single").asBoolean() || !roles.get(1).path("single").asBoolean() ? 0 : 1;
        JsonNode a = roles.get(first), b = roles.get(1 - first);
        boolean one = a.path("single").asBoolean();
        out.append(one ? "Eén " + names.own(name(a)) + " heeft " : "meerdere " + many(a) + " hebben ").append(b.path("single").asBoolean() ? "één " + names.own(name(b)) : "meerdere " + many(b)).append("\n\n");
    }

    private String many(JsonNode role) {
        String p = role.path("meervoudsvorm").asText(plurals.getOrDefault(role.path("id").asText(), "")).trim();
        return names.own(p.isEmpty() ? name(role) : p);
    }

    /** ALEF derives a plural that its declaration does not give; the text of the rules shows it */
    private void plurals(JsonNode linguistics) {
        if (linguistics.has("template")) plurals(Template.parse(linguistics.get("template").asText()), linguistics.path("targets"));
    }

    private void plurals(Template.Mark m, JsonNode targets) {
        for (Template p : m.parts()) if (p instanceof Template.Mark x) plurals(x, targets);
        if (m.key().isEmpty() || m.form()) return;
        String id = targets.path(m.key()).path("$ref").asText(), shown = Template.plain(m).trim();
        JsonNode to = nodes.get(id);
        if (to == null || !Set.of("Attribuut", "Rol").contains(concept(to)) || shown.equalsIgnoreCase(name(to)) || shown.equalsIgnoreCase(to.path("meervoudsvorm").asText())) return;
        String other = plurals.put(id, shown);
        if (other != null && !other.equalsIgnoreCase(shown)) throw new SmiRefusal("the name '" + name(to) + "' written as '" + other + "' and '" + shown + "'");
    }

    /** whether a version holds in some part of the calculation year */
    private boolean holds(JsonNode version) {
        JsonNode g = version.path("geldigheid");
        if (year == null || g.path("altijdGeldig").asBoolean()) return true;
        return (!g.has("van") || year(g.get("van")) <= year) && (!g.has("tm") || year(g.get("tm")) >= year);
    }

    private static int year(JsonNode date) { return Integer.parseInt(date.asText().substring(0, 4)); }

    private static String article(JsonNode n) {
        String a = n.path("lidwoord").asText().trim();
        return a.isEmpty() ? "" : a + " ";
    }

    private void characteristic(String key, JsonNode k, StringBuilder out) {
        String period = periods.getOrDefault(key, "geen"), n = names.own(name(k));
        usedPeriods.add(key);
        out.append("    ").append(k.path("bijvoeglijk").asBoolean() ? "is " + n + " kenmerk (bijvoeglijk)" : article(k) + n + " kenmerk" + (k.path("bezittelijk").asBoolean() ? " (bezittelijk)" : ""));
        out.append(switch (period) {
            case "geen" -> "";
            case "dag", "week", "maand" -> " voor elke " + period;
            case "kwartaal", "jaar" -> " voor elk " + period;
            default -> throw new SmiRefusal("no granularity: '" + period + "' of " + key);
        }).append(";\n");
    }

    /** a datatype behind its domain */
    private JsonNode resolved(JsonNode dt) {
        JsonNode at = dt;
        while (concept(at).equals("DomeinType")) {
            JsonNode domain = nodes.get(at.path("domein").path("$ref").asText());
            if (domain == null) throw new SmiRefusal("a Domein that is not in the export: '" + name(at) + "'");
            at = domain.get("datatype");
        }
        return at;
    }

    private String datatype(JsonNode dt, boolean rate) {
        String shown = name(dt);
        Matcher own = Pattern.compile("( voor elke? \\w+)$").matcher(shown);
        String period = own.find() ? own.group(1) : "";
        JsonNode r = resolved(dt);
        switch (concept(r)) {
            case "DatumTijdType":
                return switch (r.path("granulariteit").asText()) {
                    case "dag" -> "Datum in dagen" + period;
                    case "milliseconde", "nanoseconde" -> "Datum en tijd in millisecondes" + period; // the "Tijdstip" of ALEF
                    default -> throw unknown(r); // a date in hours has no counterpart in uchar
                };
            case "EnumeratieType": {
                JsonNode at = dt;
                while (concept(at).equals("DomeinType")) {
                    JsonNode domain = nodes.get(at.path("domein").path("$ref").asText());
                    if (concept(domain.path("datatype")).equals("EnumeratieType")) return domain(domain) + period;
                    at = domain.path("datatype");
                }
                throw unknown(r);
            }
            case "TekstType": return "Tekst" + period;
            case "BooleanType": return "Boolean" + period;
            case "NumeriekType", "PercentageType":
                Matcher m = NUMERIC.matcher(name(r));
                if (!m.matches()) throw unknown(r);
                String unit = dt.path("eenheid").asText(r.path("eenheid").asText());
                boolean percentage = concept(r).equals("PercentageType") && !rate;
                if (percentage && !unit.isEmpty() && !unit.equals("%")) throw new SmiRefusal("a percentage per unit is translated on a parameter only: '" + shown + "'");
                if (percentage) unit = "";
                if (rate) unit = "1" + unit.substring(1);
                for (String u : unit.split("[/ .·*]")) {
                    if (u.isEmpty() || u.equals("1")) continue;
                    if (ownUnits.contains(u)) continue;
                    if (!UNITS.containsKey(u)) throw new SmiRefusal("the unit '" + u + "' is not translated");
                    units.add(u);
                }
                return (percentage ? "Percentage (" : "Numeriek (") + m.group(1) + ")" + (unit.isEmpty() ? "" : " met eenheid " + unit) + period;
            default: throw unknown(r);
        }
    }

    // ---- rules
    private void rule(JsonNode r, StringBuilder out) {
        if (SKIPPED.contains(concept(r))) return;
        boolean table = concept(r).equals("Beslistabel");
        if (!table && !concept(r).equals("Regel")) throw unknown(r);
        List<JsonNode> versions = new ArrayList<>();
        for (JsonNode v : r.path("versies"))
            if (holds(v)) versions.add(v);
            else leftOut.add(name(r) + " (geldig " + validity(v) + ")");
        if (versions.isEmpty()) return;
        if (table) {
            for (JsonNode v : versions) table(r, v, name(r) + (versions.size() > 1 ? " versie " + (versions.indexOf(v) + 1) : ""), out);
            return;
        }
        for (JsonNode s : r.path("bronverwijzing")) out.append(statute(s));
        for (JsonNode v : versions) for (JsonNode s : v.path("bronverwijzing")) out.append(statute(s));
        header(name(r), r, out);
        StringBuilder behind = new StringBuilder();
        int count = 0;
        for (JsonNode v : versions) {
            if (!concept(v).equals("RegelVersie") || !v.path("linguistics").has("template")) throw unknown(v);
            Version version = new Version(v.get("linguistics"), false);
            version.turn(name(r));
            version.auxiliary = count;
            validity(v, version.render(), out);
            for (String a : version.behind) {
                header("voorwaarde " + ++count + " bij " + name(r), r, behind);
                validity(v, a, behind);
            }
        }
        out.append(behind);
    }

    private void header(String name, JsonNode from, StringBuilder out) {
        if (rules.has(name)) throw new SmiRefusal("two rules with the name '" + name + "'");
        rules.put(name, from.get("id").asText());
        out.append("Regel ").append(name).append("\n");
    }

    private static void validity(JsonNode version, String text, StringBuilder out) {
        out.append("    geldig ").append(validity(version)).append("\n        ").append(Names.capital(text)).append("\n\n");
    }

    /** The text of ALEF names whole years only and leaves out any other date ("altijd" for a rule from 1 July), so the dates decide. */
    private static String validity(JsonNode version) {
        JsonNode g = version.path("geldigheid");
        if (g.path("altijdGeldig").asBoolean()) return "altijd";
        LocalDate from = from(g), to = to(g);
        if (from == null && to == null) throw new SmiRefusal("a validity without a date: '" + name(version) + "'");
        String start = from == null ? "" : "vanaf " + (from.getDayOfYear() == 1 ? from.getYear() : day(from)), end = to == null ? "" : "t/m " + (to.getDayOfYear() == 1 ? to.getYear() - 1 : day(to.minusDays(1)));
        return (start + " " + end).trim();
    }

    private static String day(LocalDate d) { return "dd. " + d.getDayOfMonth() + "-" + d.getMonthValue() + "-" + d.getYear(); }

    private static LocalDate from(JsonNode validity) { return validity.has("van") ? LocalDate.parse(validity.get("van").asText()) : null; }

    /** the first day after the validity; a last year is exported as its first of January, and only the text tells it from that day */
    private static LocalDate to(JsonNode validity) {
        if (!validity.has("tm")) return null;
        LocalDate last = LocalDate.parse(validity.get("tm").asText());
        return validity.path("text").asText().endsWith("t/m " + last.getYear()) ? LocalDate.of(last.getYear() + 1, 1, 1) : last.plusDays(1);
    }

    /** A decision table is the rules that ALEF itself makes of it: one per row and conclusion, under the conditions of the row that apply. */
    private void table(JsonNode t, JsonNode v, String name, StringBuilder out) {
        if (!concept(v).equals("BeslistabelVersie")) throw unknown(v);
        JsonNode conclusions = v.path("conclusies"), conditions = v.path("condities");
        int row = 0;
        for (JsonNode r : v.path("rijen")) {
            String rowName = name + " rij " + ++row;
            JsonNode cells = r.path("cellen"); // the conclusions first, then the conditions, both in the order of the columns
            if (!concept(r).equals("BtRij") || cells.size() != conclusions.size() + conditions.size()) throw new SmiRefusal("a row without a cell for each column: '" + rowName + "'");
            Map<Integer, String> results = new LinkedHashMap<>(); // by the number of the column
            for (int i = 0; i < conclusions.size(); i++) {
                String c = conclusion(conclusions.get(i), cell(cells.get(i), "BtConclusieCell"), rowName);
                if (c != null) results.put(i + 1, c);
            }
            List<List<String>> all = new ArrayList<>(); // each condition with its alternatives
            for (int i = 0; i < conditions.size(); i++) {
                List<String> c = condition(conditions.get(i), cell(cells.get(conclusions.size() + i), "BtConditieCell"), rowName);
                if (!c.isEmpty()) all.add(c);
            }
            results.forEach((column, result) -> {
                for (JsonNode from : List.of(t, v, r)) for (JsonNode s : from.path("bronverwijzing")) out.append(statute(s));
                header(rowName + (results.size() > 1 ? ", conclusie " + column : ""), r, out);
                validity(v, result + conditions(all) + ".", out);
            });
        }
    }

    private Version cell(JsonNode cell, String concept) {
        if (!concept(cell).equals(concept)) throw unknown(cell);
        return new Version(cell.get("linguistics"), false);
    }

    /** the result of a rule, or null for a characteristic that a row does not give */
    private String conclusion(JsonNode column, Version cell, String row) {
        String head = new Version(column.get("linguistics"), true).render();
        switch (concept(column)) {
            case "BtAttribuutConclusie" -> {
                if (cell.values().size() != 1) throw new SmiRefusal("a list as a conclusion: '" + row + "'");
                return head + " " + cell.values().get(0);
            }
            case "BtKenmerkConclusie" -> { return truth(cell, row) ? head : null; }
            default -> throw unknown(column);
        }
    }

    /** the alternatives of which one must hold; none for a condition that does not apply to the row */
    private List<String> condition(JsonNode column, Version cell, String row) {
        List<String> values = cell.values();
        if (values.equals(List.of("n.v.t."))) return List.of();
        Version head = new Version(column.get("linguistics"), false);
        switch (concept(column)) {
            case "BtAttribuutConditie" -> {
                String h = head.render().replaceFirst("^indien ", "");
                if (values.contains("leeg")) {
                    Matcher equal = Pattern.compile("(?s)(.*) (on)?gelijk (is|zijn) aan$").matcher(h);
                    if (values.size() > 1 || !equal.matches() || equal.group(1).endsWith(" of")) throw new SmiRefusal("'leeg' in a list or under another comparison than equal or unequal: '" + row + "'");
                    return List.of(equal.group(1) + (equal.group(2) == null ? " leeg " : " gevuld ") + equal.group(3));
                }
                if (values.size() > 1 && !h.matches("(?s).*(?<! of) gelijk (is|zijn) aan"))
                    throw new SmiRefusal("a list under another comparison than equal: '" + row + "'");
                return values.stream().map(x -> h + " " + x).toList();
            }
            case "BtBoolConditie" -> { return List.of((truth(cell, row) ? head.render() : head.negated()).replaceFirst("^indien ", "")); }
            default -> throw unknown(column);
        }
    }

    private static boolean truth(Version cell, String row) {
        String value = String.join(",", cell.values());
        if (!value.equals("waar") && !value.equals("onwaar")) throw new SmiRefusal("a characteristic or condition with another value than waar and onwaar: '" + row + "'");
        return value.equals("waar");
    }

    private static String conditions(List<List<String>> all) {
        if (all.isEmpty()) return "";
        String line = "\n        ";
        if (all.size() == 1) {
            List<String> only = all.get(0);
            return line + "indien " + (only.size() == 1 ? only.get(0) : "er aan ten minste één van de volgende voorwaarden wordt voldaan:" + line + "• " + String.join(line + "• ", only));
        }
        StringBuilder out = new StringBuilder(line + "indien er aan alle volgende voorwaarden wordt voldaan:");
        for (List<String> c : all)
            out.append(line).append("• ").append(c.size() == 1 ? c.get(0) : "er wordt voldaan aan ten minste één van de volgende voorwaarden:" + line + "    •• " + String.join(line + "    •• ", c));
        return out.toString();
    }

    /** the statute annotation of the rule, which every uchar backend carries to its results */
    private static String statute(JsonNode s) {
        String text = s.path("tekst").asText().replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim(), url = s.path("url").asText().trim();
        if (text.isEmpty() && url.isEmpty()) throw new SmiRefusal("a Bronverwijzing without a text and a url");
        return "// Bron: " + (text.isEmpty() ? url : url.isEmpty() ? text : text + " (" + url + ")") + "\n";
    }

    private final class Version {
        private final JsonNode targets, origins;
        private final Template.Mark root;
        /** the subject of a rule on "de echtgenoot van een belanghebbende" and the role that leads back from it; null for any other rule */
        private JsonNode turned, back;
        private String rule, role;
        /** the number of auxiliary rules before this version, and those of this version */
        private int auxiliary;
        private final List<String> behind = new ArrayList<>();
        /** in a creation of facts uchar wants each step written out, not "zijn" */
        private boolean writtenOut;
        /** a conclusion of a decision table, whose every column names the subject of its rules: "een betaling" */
        private final boolean conclusion;

        Version(JsonNode linguistics, boolean conclusion) {
            this.conclusion = conclusion;
            targets = linguistics.path("targets");
            origins = linguistics.path("origins");
            root = Template.parse(linguistics.get("template").asText());
        }

        /**
         * A rule on a role is a rule on the object type in uchar, so "een echtgenoot is …" would hold for a persoon who is nobody's echtgenoot as well.
         * The role becomes a condition of its own, before the other.
         */
        String render() {
            if (role == null) return render(root, 0);
            List<Template> ps = root.parts();
            boolean condition = ps.size() == 4 && plain(ps, 1).equals(" indien ") && plain(ps, 3).equals(".");
            if (!condition && !(ps.size() == 2 && plain(ps, 1).equals("."))) throw new SmiRefusal("a rule on the role '" + role + "' of another form");
            String given = part(ps.get(0), 0), line = "\n        ";
            if (!condition) return given + line + "indien hij een " + role + " is.";
            String other = part(ps.get(2), 1).replaceFirst("^er aan (.*) wordt voldaan:", "er wordt voldaan aan $1:");
            return given + line + "indien er aan alle volgende voorwaarden wordt voldaan:" + line + "• hij is een " + role + line + "• " + other + ".";
        }

        /**
         * A rule of uchar writes on its own subject. "De echtgenoot van een belanghebbende is …" becomes a rule on an echtgenoot, which reads
         * "zijn belanghebbende"; that is the same rule only where an echtgenoot has one belanghebbende at most. ALEF's own Java does it like this.
         */
        void turn(String rule) {
            this.rule = rule;
            if (!(root.parts().get(0) instanceof Template.Mark given) || !concept(given).equals("KenmerkToekenning")) return;
            if (!(given.parts().get(0) instanceof Template.Mark s)) return;
            if (concept(s).equals("UnivOnderwerp") && s.parts().get(1) instanceof Template.Mark u && isRole(u)) role = names.own(Template.plain(u).trim());
            if (!concept(s).equals("Selectie")) return;
            List<Template> ps = s.parts();
            if (ps.size() != 4 || !plain(ps, 0).matches("(?i)(de|het|een) ") || !plain(ps, 2).equals(" van ") || !concept(ps.get(3)).equals("UnivOnderwerp") || !(((Template.Mark) ps.get(3)).parts().get(1) instanceof Template.Mark universal))
                throw new SmiRefusal("a characteristic of an object further away than one relation: '" + Template.plain(s) + "'");
            String element = target((Template.Mark) ps.get(1)), from = target(universal);
            for (JsonNode f : nodes.values())
                if (Smi.concept(f).equals("FeitType") && f.path("rollen").size() == 2)
                    for (int i = 0; i < 2; i++)
                        if (f.get("rollen").get(i).path("id").asText().equals(element)) {
                            turned = f.get("rollen").get(i);
                            back = f.get("rollen").get(1 - i);
                        }
            if (turned == null) throw new SmiRefusal("a characteristic of something that is no role: '" + Template.plain(s) + "'");
            role = names.own(name(turned));
            if (!from.equals(back.path("id").asText()) && !from.equals(back.path("objecttype").path("$ref").asText())) throw new SmiRefusal("a role of a subject from another relation: '" + Template.plain(s) + "'");
            if (!back.path("single").asBoolean()) throw new SmiRefusal("a characteristic of '" + Template.plain(s) + "', where one " + name(turned) + " can have several of them");
        }

        /** a subject by the name of a role, "een biologische co-ouder" */
        private boolean isRole(Template.Mark t) {
            String shown = Template.plain(t).trim();
            return !types.containsKey(shown.toLowerCase()) && chosen.stream().map(nodes::get).anyMatch(n -> Smi.concept(n).equals("Rol") && name(n).equalsIgnoreCase(shown));
        }

        /** a reference without a target in the export, by which ALEF means an object that the rule named before; else null */
        private String named(Template t) {
            if (!concept(t).equals("Expressie")) return null;
            List<Template> ps = ((Template.Mark) t).parts();
            return ps.size() == 2 && plain(ps, 0).matches("(?i)de |het ") && ps.get(1) instanceof Template.Mark r && !r.form() && !nodes.containsKey(target(r)) ? Template.plain(r).trim() : null;
        }

        /** "het huwelijk", behind "het huwelijk van de echtgenoot": what it stands for; the form itself where nothing named it before */
        private Template meant(Template t) {
            String name = named(t);
            if (name == null || subject(t)) return t;
            Map<String, Template> found = new LinkedHashMap<>();
            selections(root, name, found);
            if (found.size() > 1) throw new SmiRefusal("'" + Template.plain(t) + "' can be " + String.join(" or ", found.keySet()));
            return found.isEmpty() ? t : found.values().iterator().next();
        }

        private void selections(Template.Mark m, String name, Map<String, Template> found) {
            List<Template> ps = m.parts();
            if (concept(m).equals("Selectie") && ps.size() == 4 && plain(ps, 2).equals(" van ") && ps.get(1) instanceof Template.Mark r && !r.form()
                    && Smi.concept(nodes.getOrDefault(target(r), export)).equals("Rol") && Template.plain(r).trim().equalsIgnoreCase(name)) found.put(Template.plain(m), m);
            for (Template p : ps) if (p instanceof Template.Mark x) selections(x, name, found);
        }

        /** "het samenlevingscontract van de belanghebbende heeft geen verzoek" in a turned rule: two relations away, so the belanghebbende gets a characteristic of its own for it */
        private String overTwo(List<Template> ps) {
            if (turned == null || ps.size() < 3 || ps.size() > 4 || !(meant(ps.get(0)) instanceof Template.Mark s) || !concept(s).equals("Selectie") || !(ps.get(2) instanceof Template.Mark k)
                    || !Smi.concept(nodes.getOrDefault(target(k), export)).equals("Kenmerk")) return null;
            List<Template> path = s.parts();
            if (path.size() != 4 || !plain(path, 2).equals(" van ") || !refersBack(path.get(3)) || !(path.get(1) instanceof Template.Mark role)) return null;
            JsonNode characteristic = nodes.get(target(k));
            String verb = plain(ps, 1) + (ps.size() == 4 ? plain(ps, 3) : ""), name = reference(k, false);
            Matcher m = Pattern.compile(" (?:(heeft) (een|geen)|(is)( niet)?) | (?:(een|geen)  ?heeft|(niet )?is)").matcher(verb);
            if (!m.matches() || timed) throw new SmiRefusal("a condition over two relations of another form: '" + Template.plain(new Template.Mark("", ps)) + "'");
            boolean has = verb.contains("heeft"), not = verb.matches(".*\\b(geen|niet)\\b.*");
            String type = types.get(name(nodes.get(back.path("objecttype").path("$ref").asText())).toLowerCase());
            String own = ("voorwaarde " + (auxiliary + behind.size() + 1) + " bij " + rule).toLowerCase().replaceAll("[^\\p{L}\\p{N}]+", "-").replaceFirst("-$", "");
            auxiliaries.computeIfAbsent(type, x -> new ArrayList<>()).add(own);
            behind.add("een " + type + " is " + own + "\n        indien zijn " + reference(role, false) + " " + (not ? has ? "geen " : "niet " : has ? article(characteristic) : "") + name + (has ? " heeft." : " is."));
            String subject = "zijn " + names.own(name(back));
            return ps.size() == 4 ? subject + " " + own + " is" : subject + " is " + own;
        }

        /** the value of a cell, or the values of a list ("1, 2 of 3") */
        List<String> values() {
            if (root.parts().size() != 1 || !(root.parts().get(0) instanceof Template.Mark m)) throw new SmiRefusal("a cell of another form: '" + Template.plain(root) + "'");
            List<String> out = new ArrayList<>();
            values(m, out);
            return out;
        }

        private void values(Template.Mark m, List<String> out) {
            List<Template> ps = m.parts();
            if (concept(m).equals("Expressie") && ps.size() == 3 && ps.get(0) instanceof Template.Mark a && ps.get(1) instanceof Template.Text t && ps.get(2) instanceof Template.Mark b && t.text().matches(", ?| of | en ")) {
                values(a, out);
                values(b, out);
            } else out.add(part(m, 0));
        }

        /** the condition as ALEF negates it for "onwaar": a characteristic, or whether there is a value */
        String negated() {
            if (root.parts().size() != 2 || !(root.parts().get(1) instanceof Template.Mark m)) throw new SmiRefusal("a condition of another form: '" + Template.plain(root) + "'");
            List<Template> ps = new ArrayList<>(m.parts());
            int last = ps.size() - 1;
            String verb = plain(ps, last);
            if (ps.size() == 2 && verb.matches(" (leeg|gevuld) (is|zijn)")) ps.set(1, new Template.Text(verb.startsWith(" leeg") ? verb.replace("leeg", "gevuld") : verb.replace("gevuld", "leeg")));
            else {
                String not = switch (plain(ps, 1)) {
                    case " " -> " niet ";
                    case " niet " -> " ";
                    case " een " -> " geen ";
                    case " geen " -> " een ";
                    default -> null;
                };
                if (ps.size() != 4 || not == null || !(ps.get(2) instanceof Template.Mark k) || k.form() || !verb.matches(" (is|zijn|heeft|hebben)")) throw new SmiRefusal("'onwaar' under a condition other than a characteristic, leeg or gevuld: '" + Template.plain(root) + "'");
                ps.set(1, new Template.Text(not));
            }
            return render(new Template.Mark(m.key(), ps), 0);
        }

        private String concept(Template t) { return t instanceof Template.Mark m && m.form() ? Smi.concept(origins.path(m.key())) : ""; }

        private String target(Template.Mark t) { return targets.path(t.key()).path("$ref").asText(); }

        /** "de betaling", which refers back to the subject of the rule */
        private boolean subject(Template t) { return turned != null ? name(turned).equalsIgnoreCase(named(t)) : !conclusion && refersBack(t); }

        private boolean refersBack(Template t) {
            if (!concept(t).equals("Expressie")) return false;
            List<Template> ps = ((Template.Mark) t).parts();
            return ps.size() == 2 && ps.get(0) instanceof Template.Text a && a.text().matches("(?i)de |het ") && ps.get(1) instanceof Template.Mark r && !r.form()
                    && Smi.concept(nodes.getOrDefault(target(r), export)).equals("UnivOnderwerp");
        }

        /** the place of the subject behind a member that starts at i, with the labels of its dimensions before or after it; else -1 */
        private int ownMember(List<Template> ps, int i) {
            if (writtenOut) return -1;
            for (int j = i; j + 2 < ps.size() && ps.get(j) instanceof Template.Mark r && !r.form(); j += 2) {
                if (ps.get(j + 1) instanceof Template.Text v && v.text().equals(" van ") && subject(ps.get(j + 2))) return j + 2;
                if (!label(r) && !label(ps.get(j + 2))) return -1;
            }
            return -1;
        }

        private boolean label(Template t) { return t instanceof Template.Mark r && !r.form() && Smi.concept(nodes.getOrDefault(target(r), export)).equals("Label"); }

        /** the one reference of a form that is a reference alone, or null */
        private Template.Mark only(Template t) {
            if (!(t instanceof Template.Mark m)) return null;
            if (!m.form()) return m;
            return m.parts().size() == 1 ? only(m.parts().get(0)) : null;
        }

        private String render(Template.Mark m, int depth) {
            String kind = concept(m);
            List<Template> ps = m.parts();
            // the percentage of a value, for a percentage per unit of time: ALEF's 3 (%/jr) stays 3
            if (kind.equals("Expressie") && ps.size() == 3 && ps.get(1) instanceof Template.Text of && of.text().equals(" van ") && only(ps.get(0)) != null && rates.contains(target(only(ps.get(0)))))
                return "((" + reference(only(ps.get(0)), true) + " maal " + part(ps.get(2), depth) + ") gedeeld door 100)";
            if (turned != null && kind.equals("Selectie") && m == ((Template.Mark) root.parts().get(0)).parts().get(0)) return "een " + reference((Template.Mark) ps.get(1), false);
            if (kind.equals("EnkeleVoorwaarde")) {
                String two = overTwo(ps);
                if (two != null) return two;
                // "zijn huwelijk voldoet aan …" with conditions that name the marriage themselves
                Matcher all = Pattern.compile("(?s) (?:voldoet aan (.*?)|aan (.*?) voldoet)(: -+ ?)").matcher(plain(ps, 1));
                if (ps.size() > 2 && concept(ps.get(0)).equals("Selectie") && all.matches()) {
                    List<Template> spread = new ArrayList<>(ps.subList(2, ps.size()));
                    spread.add(0, new Template.Text((all.group(1) != null ? "er wordt voldaan aan " + all.group(1) : "er aan " + all.group(2) + " wordt voldaan") + all.group(3)));
                    ps = spread;
                    kind = "SamengesteldeVoorwaarde";
                }
            }
            if (kind.equals("FeitCreatie")) writtenOut = true;
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < ps.size(); i++) {
                Template p = meant(ps.get(i));
                // "de vervaldatum van de betaling" reads "zijn vervaldatum"
                int own = p instanceof Template.Text a && a.text().matches("(?is).*\\b(de|het) ") ? ownMember(ps, i + 1) : -1;
                if (own >= 0) {
                    out.append(((Template.Text) p).text().replaceFirst("(?i)(de|het) $", "zijn "));
                    for (int j = i + 1; j < own - 1; j++) out.append(ps.get(j) instanceof Template.Mark r ? reference(r, false) : Template.plain(ps.get(j)));
                    i = own;
                } else if (kind.equals("Verdeling") && plain(ps, i - 1).endsWith("als onverdeelde rest blijft ")) out.append(remainder((Template.Mark) p));
                else if (subject(p) && i > 1 && ps.get(i - 2) instanceof Template.Mark && plain(ps, i - 3).matches("(?is).*\\balle ")) { // the subject of a set is written out
                    List<Template> s = ((Template.Mark) p).parts();
                    out.append(((Template.Text) s.get(0)).text()).append(reference((Template.Mark) s.get(1), false));
                } else if (subject(p) && plain(ps, i - 1).endsWith(" van ")) { // "het aantal bladeren van de boom"
                    List<Template> s = ((Template.Mark) p).parts();
                    out.append(((Template.Text) s.get(0)).text()).append(reference((Template.Mark) s.get(1), false));
                } else if (subject(p)) out.append("hij");
                else if (turned != null && refersBack(p)) out.append("zijn ").append(names.own(name(back)));
                else if (refersBack(p)) out.append("een ").append(reference((Template.Mark) ((Template.Mark) p).parts().get(1), false));
                else if (p instanceof Template.Mark) out.append(part(p, depth + (kind.equals("SamengesteldeVoorwaarde") ? 1 : 0)));
                else out.append(text(((Template.Text) p).text(), kind, i + 1 < ps.size() ? ps.get(i + 1) : null, depth));
            }
            if (kind.equals("Expressie") && plain(ps, 0).matches("(?i)(de|een) datum en tijd met jaar: ")) return moment(ps, out.toString());
            if (kind.equals("FeitCreatie")) {
                writtenOut = false;
                return out.toString().replaceFirst(" is (de|het) ", " is een ");
            }
            return kind.equals("Verdeling") ? allocation(out.toString()) : out.toString();
        }

        /** a point in time from its parts: uchar wants each of them, and the milliseconds instead of the nanoseconds */
        private String moment(List<Template> ps, String s) {
            StringBuilder parts = new StringBuilder();
            for (Template p : ps) if (p instanceof Template.Text x) parts.append(x.text());
            if (!parts.toString().replaceAll("\\s+", "").matches("(?i)(de|een)datumentijdmetjaar:,maand:,dag:(enuur:|,uur:(enminuut:|,minuut:enseconde:))"))
                throw new SmiRefusal("a point in time from other parts than year, month, day, hour, minute and second: '" + s + "'");
            String last = parts.toString().contains("seconde:") ? "seconde" : parts.toString().contains("minuut:") ? "minuut" : "uur";
            return s.replaceFirst("(?i)(de|een) datum en tijd met ", "de datumtijd met ").replaceFirst("(?s) en " + last + ":(?!.* en " + last + ":)", ", " + last + ":")
                    + (last.equals("uur") ? ", minuut: 0" : "") + (last.equals("seconde") ? "" : ", seconde: 0") + " en milliseconde: 0";
        }

        /** the attribute of the rest, with the source of the allocation written out */
        private String remainder(Template.Mark m) {
            Template.Mark attribute = m.parts().stream().filter(p -> p instanceof Template.Mark r && !r.form()).map(p -> (Template.Mark) p).findFirst().orElseThrow(() -> new SmiRefusal("a rest of another form: '" + Template.plain(m) + "'"));
            Template.Mark source = source(root);
            if (source == null) throw new SmiRefusal("an allocation without a source: '" + Template.plain(root) + "'");
            return article(nodes.get(target(attribute))) + reference(attribute, false) + " van " + article(nodes.get(target(source))) + reference(source, false);
        }

        /** the object type in the subject of the rule ("een Verdeler") */
        private Template.Mark source(Template.Mark m) {
            for (Template p : m.parts())
                if (p instanceof Template.Mark x) {
                    if (concept(x).equals("UnivOnderwerp")) return (Template.Mark) x.parts().stream().filter(r -> r instanceof Template.Mark).findFirst().orElse(null);
                    Template.Mark found = source(x);
                    if (found != null) return found;
                }
            return null;
        }

        /** the lines of an allocation: ALEF writes the way of dividing before the colon and the rest as a member of the list */
        private String allocation(String s) {
            int at = s.indexOf("waarbij wordt verdeeld");
            if (at < 0) throw new SmiRefusal("an allocation of another form: '" + s + "'");
            String line = "\n        - ", head = s.substring(0, at + 22), rest = s.substring(at + 22).trim();
            if (rest.startsWith(": - ")) rest = rest.substring(4);
            List<String> parts = new ArrayList<>(List.of(rest.split(":? - ")));
            if (parts.stream().anyMatch(p -> p.contains(" en daarbinnen op volgorde van "))) throw new SmiRefusal("an allocation in the order of more than one attribute has no counterpart in uchar");
            if (parts.get(0).equals("in gelijke delen") && parts.stream().anyMatch(p -> p.startsWith("met een maximum van ")))
                throw new SmiRefusal("an allocation in equal shares with a maximum has no counterpart in uchar (WF-025)");
            String left = parts.get(parts.size() - 1).startsWith("als onverdeelde rest blijft ") ? parts.remove(parts.size() - 1) : null;
            if (parts.size() == 1 && left == null) return head + " " + parts.get(0);
            return head + ":" + line + String.join("," + line, parts) + (left == null ? "" : ".\n        " + Names.capital(left));
        }

        private static String plain(List<Template> ps, int i) { return i < 0 ? "" : Template.plain(ps.get(i)); }

        private String part(Template p, int depth) {
            if (subject(p)) return "hij";
            Template.Mark m = (Template.Mark) p;
            return m.form() ? render(m, depth) : reference(m, false);
        }

        private String text(String s, String kind, Template next, int depth) {
            // the members of a composite condition go on lines of their own, with a sign per level
            if (kind.equals("SamengesteldeVoorwaarde") && (concept(next).endsWith("Voorwaarde") || concept(next).equals("Periode")) && s.matches("(?s).*[-•] ?$"))
                s = s.replaceFirst("\\s*[-•]+ ?$", "\n        " + "    ".repeat(depth) + "•".repeat(depth + 1) + " ");
            // the exception of a condition behind such a list starts a line as well
            if (s.equals(" indien ")) s = "\n        indien ";
            // "heeft een verzoek": uchar writes the article of the declaration
            if (next instanceof Template.Mark r && !r.form() && nodes.getOrDefault(target(r), export).path("bezittelijk").asBoolean() && s.matches("(?s)(.* )?heeft een ")) s = s.replaceFirst("een $", article(nodes.get(target(r))));
            // uchar writes the article of the attribute that gives the order
            if (kind.equals("Verdeling") && next instanceof Template.Mark r && s.matches("(?s).*op volgorde van (toenemende?|afnemende?) $"))
                s = s.replaceFirst("(toenemend|afnemend)e? $", "$1e " + article(nodes.getOrDefault(target(r), export)));
            if (s.contains("half richting nul")) throw new SmiRefusal("rounding with a half towards zero has no counterpart in uchar");
            s = time(s);
            // "3 uren": a unit of ALEF itself that no datatype has to name
            if (next instanceof Template.Mark r && !r.form() && !nodes.containsKey(target(r)) && s.matches("(?s).*\\d ?$"))
                DECLARED.forEach((u, d) -> { if (List.of(d.split(" |\\(mv: |\\)")).contains(Template.plain(r).trim())) units.add(u); });
            if (kind.equals("Expressie")) s = s.replaceFirst("^(?i)het maximum van ", "de maximale waarde van ").replaceFirst("^(?i)het minimum van ", "de minimale waarde van ");
            if (kind.equals("Expressie") && s.matches("(?i)het aantal voorkomens van .*")) throw new SmiRefusal("a count over a dimension is not translated: '" + s + "'");
            if (kind.equals("Expressie")) s = s.replace(" afgerond op een geheel getal", " afgerond op 0 decimalen");
            return s;
        }

        /** a literal with a time of day: uchar writes the hour in two digits and the second in three decimals */
        private static String time(String s) {
            return Pattern.compile("(dd\\. \\d+-\\d+-\\d{4}) (\\d{1,2})(:\\d{2}:\\d{2})\\.(\\d+)").matcher(s).replaceAll(m -> {
                if (!m.group(4).matches("\\d{1,3}0*")) throw new SmiRefusal("a time in parts of a millisecond has no counterpart in uchar: '" + m.group() + "'");
                return m.group(1) + " " + "0".repeat(2 - m.group(2).length()) + m.group(2) + m.group(3) + "." + (m.group(4) + "00").substring(0, 3);
            });
        }

        /** a reference as uchar spells its name; the text may carry an article or a plural */
        private String reference(Template.Mark t, boolean rate) {
            String shown = Template.plain(t).trim(), id = target(t);
            JsonNode to = nodes.get(id);
            if (to == null) { // a base concept of ALEF: a unit, a period or a day kind
                if (shown.equals("schrikkeldag")) leapDay = true;
                return shown;
            }
            if (!chosen.contains(id)) throw new SmiRefusal("a reference to another model: '" + shown + "' of " + to.path("locatie").path("model").asText(id));
            String name = name(to);
            switch (Smi.concept(to)) {
                case "ObjectType", "UnivOnderwerp" -> {
                    String type = types.get(name.toLowerCase()), plural = to.path("meervoudsvorm").asText();
                    if ((role != null || writtenOut) && shown.equalsIgnoreCase(name) && isRole(t)) return names.own(name);
                    if (type == null) throw new SmiRefusal("an object that is no object type: '" + shown + "'");
                    if (shown.equalsIgnoreCase(name)) return type;
                    if (shown.equalsIgnoreCase(plural)) return Names.type(plural);
                    throw new SmiRefusal("the object type '" + name + "' written as '" + shown + "'");
                }
                case "Label", "EnumeratieWaarde" -> {
                    if (!shown.equals(Smi.concept(to).equals("Label") ? name : "'" + name + "'")) throw new SmiRefusal("the name '" + name + "' written as '" + shown + "'");
                    return shown;
                }
                case "Dimensie" -> { // "over alle talen", "over de talen vanaf …"
                    String plural = to.path("meervoudsvorm").asText().trim();
                    if (!shown.matches("(alle|de) .*") || !shown.substring(shown.indexOf(' ') + 1).equalsIgnoreCase(plural)) throw new SmiRefusal("the dimension '" + name + "' written as '" + shown + "'");
                    return shown.substring(0, shown.indexOf(' ') + 1) + names.member(plural);
                }
                case "BasisEenheid" -> { return to.path("afkorting").asText(); }
                case "Attribuut", "Kenmerk", "Parameter", "Rol" -> {
                    boolean parameter = Smi.concept(to).equals("Parameter");
                    if (rates.contains(id) && !rate) throw new SmiRefusal("a percentage per unit of time is translated as a percentage of a value only: '" + shown + "'");
                    String plural = to.path("meervoudsvorm").asText(plurals.getOrDefault(id, "")).trim();
                    if (!plural.isEmpty() && shown.equalsIgnoreCase(plural)) return parameter ? names.member(shown) : names.own(shown);
                    int at = shown.toLowerCase().indexOf(name.toLowerCase());
                    if (at < 0) {
                        if ((parameter ? names.member(name) : names.own(name)).equals(name)) return shown;
                        throw new SmiRefusal("the name '" + name + "' written as '" + shown + "'");
                    }
                    return shown.substring(0, at) + (parameter ? names.member(name) : names.own(name)) + shown.substring(at + name.length());
                }
                default -> throw new SmiRefusal("a reference to a " + Smi.concept(to) + " is not translated: '" + shown + "'");
            }
        }
    }
}
