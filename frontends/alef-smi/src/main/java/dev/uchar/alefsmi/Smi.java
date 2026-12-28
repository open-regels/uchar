package dev.uchar.alefsmi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
    private static final Pattern NUMERIC = Pattern.compile("(?:Numeriek|Percentage) ?\\((.*?)(?: in [^)]*)?\\)( voor elke? \\w+)?");
    private static final Map<String, String> UNITS = Map.of("€", "Munt", "dg", "Tijd", "wk", "Tijd", "mnd", "Tijd", "kw", "Tijd", "jr", "Tijd");
    private static final Map<String, String> DECLARED = new LinkedHashMap<>();

    static {
        DECLARED.put("€", "de euro (mv: euros) EUR €");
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
    private boolean leapDay, timed;

    /** @param periods per characteristic "type.name" the granularity (dag, week, maand, kwartaal, jaar) or "geen" */
    public Smi(JsonNode export, Map<String, String> periods) {
        if (!export.path("smiVersion").asText().equals("1.0")) throw new SmiRefusal("no SMI export of version 1.0 but '" + export.path("smiVersion").asText() + "'");
        this.export = export;
        this.periods = periods;
        index(export);
    }

    private void index(JsonNode n) {
        if (n.path("id").isTextual()) nodes.putIfAbsent(n.get("id").asText(), n);
        for (JsonNode x : n) index(x);
    }

    private static String concept(JsonNode n) { return n.path("concept").asText(); }

    private static String name(JsonNode n) { return n.path("presentation").asText().trim(); }

    private static SmiRefusal unknown(JsonNode n) { return new SmiRefusal("a " + concept(n) + " is not translated: '" + name(n) + "'"); }

    /** the RegelSpraak source */
    public String source() {
        List<JsonNode> groups = new ArrayList<>(), models = new ArrayList<>();
        for (JsonNode r : export.path("rootnodes"))
            switch (concept(r)) {
                case "ObjectModel" -> models.add(r);
                case "Regelgroep" -> groups.add(r);
                default -> { if (!MESSAGES.contains(concept(r))) throw unknown(r); }
            }
        StringBuilder declarations = new StringBuilder(), text = new StringBuilder();
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) if (concept(e).equals("ObjectType")) types.put(name(e).toLowerCase(), Names.type(name(e)));
        askPeriods(models);
        for (JsonNode m : models) for (JsonNode e : m.path("elem")) declaration(e, declarations);
        for (String p : periods.keySet()) if (!usedPeriods.contains(p)) throw new SmiRefusal("no characteristic '" + p + "' in the export");
        for (JsonNode g : groups) {
            if (g.path("recursief").asBoolean()) throw new SmiRefusal("a recursive Regelgroep is not translated: '" + name(g) + "'");
            for (JsonNode r : g.path("inhoud")) rule(r, text);
        }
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
        return out.append(declarations).append(text).toString().stripTrailing() + "\n";
    }

    /** what a reader needs to go from a uchar result back to ALEF: the id per rule, and the names that were joined */
    public JsonNode names() {
        ObjectNode out = new ObjectMapper().createObjectNode();
        out.put("alefVersion", export.path("alefVersion").asText());
        out.set("rules", rules);
        ObjectNode n = out.putObject("names");
        names.joined.forEach(n::put);
        return out;
    }

    // ---- declarations
    /** The export does not say whether a characteristic changes over time, so in a model with time it must be told. */
    private void askPeriods(List<JsonNode> models) {
        timed = export.toString().contains(" voor elk") || nodes.values().stream().anyMatch(n -> concept(n).equals("Periode"));
        if (!timed) return;
        List<String> open = new ArrayList<>();
        for (JsonNode m : models)
            for (JsonNode t : m.path("elem"))
                for (JsonNode k : t.path("elem"))
                    if (concept(k).equals("Kenmerk") && !periods.containsKey(name(t) + "." + name(k))) open.add(name(t) + "." + name(k));
        if (!open.isEmpty()) throw new SmiRefusal("the export does not say whether these characteristics change over time; tell it with --kenmerk <name>=<dag|week|maand|kwartaal|jaar|geen>: " + String.join(", ", open));
    }

    private void declaration(JsonNode e, StringBuilder out) {
        switch (concept(e)) {
            case "Domein" -> {} // written out where it is used
            case "Parameter" -> {
                JsonNode dt = resolved(e.get("datatype"));
                if (concept(dt).equals("PercentageType") && e.get("datatype").path("eenheid").asText(dt.path("eenheid").asText()).startsWith("%/")) rates.add(e.get("id").asText());
                out.append("Parameter ").append(article(e)).append(names.member(name(e))).append(" : ").append(datatype(e.get("datatype"), rates.contains(e.get("id").asText()))).append(";\n\n");
            }
            case "ObjectType" -> {
                String plural = e.path("meervoudsvorm").asText();
                out.append("Objecttype ").append(article(e)).append(Names.type(name(e))).append(plural.isEmpty() ? "" : " (mv: " + Names.type(plural) + ")").append(e.path("bezield").asBoolean() ? " (bezield)" : "").append("\n");
                for (JsonNode m : e.path("elem"))
                    switch (concept(m)) {
                        case "Attribuut" -> out.append("    ").append(article(m)).append(names.member(name(m))).append(" ").append(datatype(m.get("datatype"), false)).append(";\n");
                        case "Kenmerk" -> characteristic(name(e) + "." + name(m), m, out);
                        default -> { if (!SKIPPED.contains(concept(m))) throw unknown(m); }
                    }
                out.append("\n");
            }
            default -> { if (!SKIPPED.contains(concept(e))) throw unknown(e); }
        }
    }

    private static String article(JsonNode n) {
        String a = n.path("lidwoord").asText().trim();
        return a.isEmpty() ? "" : a + " ";
    }

    private void characteristic(String key, JsonNode k, StringBuilder out) {
        String period = periods.getOrDefault(key, "geen"), n = names.member(name(k));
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
                if (!r.path("granulariteit").asText().equals("dag")) throw unknown(r);
                return "Datum in dagen" + period;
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
        if (!concept(r).equals("Regel")) throw unknown(r);
        for (JsonNode s : r.path("bronverwijzing")) out.append(statute(s));
        for (JsonNode v : r.path("versies")) for (JsonNode s : v.path("bronverwijzing")) out.append(statute(s));
        if (rules.has(name(r))) throw new SmiRefusal("two rules with the name '" + name(r) + "'");
        rules.put(name(r), r.get("id").asText());
        out.append("Regel ").append(name(r)).append("\n");
        for (JsonNode v : r.path("versies")) {
            if (!concept(v).equals("RegelVersie") || !v.path("linguistics").has("template")) throw unknown(v);
            JsonNode l = v.get("linguistics");
            String text = new Version(l).render();
            out.append("    geldig ").append(v.path("geldigheid").path("text").asText()).append("\n        ").append(Names.capital(text)).append("\n\n");
        }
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

        Version(JsonNode linguistics) {
            targets = linguistics.path("targets");
            origins = linguistics.path("origins");
            root = Template.parse(linguistics.get("template").asText());
        }

        String render() { return render(root, 0); }

        private String concept(Template t) { return t instanceof Template.Mark m && m.form() ? Smi.concept(origins.path(m.key())) : ""; }

        private String target(Template.Mark t) { return targets.path(t.key()).path("$ref").asText(); }

        /** "de betaling", which refers back to the subject of the rule */
        private boolean subject(Template t) {
            if (!concept(t).equals("Expressie")) return false;
            List<Template> ps = ((Template.Mark) t).parts();
            return ps.size() == 2 && ps.get(0) instanceof Template.Text a && a.text().matches("(?i)de |het ") && ps.get(1) instanceof Template.Mark r && !r.form()
                    && Smi.concept(nodes.getOrDefault(target(r), export)).equals("UnivOnderwerp");
        }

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
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < ps.size(); i++) {
                Template p = ps.get(i);
                // "de vervaldatum van de betaling" reads "zijn vervaldatum"
                if (i + 3 < ps.size() && p instanceof Template.Text a && a.text().matches("(?is).*\\b(de|het) ") && ps.get(i + 1) instanceof Template.Mark r && !r.form()
                        && ps.get(i + 2) instanceof Template.Text v && v.text().equals(" van ") && subject(ps.get(i + 3))) {
                    out.append(a.text().replaceFirst("(?i)(de|het) $", "zijn ")).append(reference(r, false));
                    i += 3;
                } else if (subject(p)) out.append("hij");
                else if (p instanceof Template.Mark) out.append(part(p, depth + (kind.equals("SamengesteldeVoorwaarde") ? 1 : 0)));
                else out.append(text(((Template.Text) p).text(), kind, i + 1 < ps.size() ? ps.get(i + 1) : null, depth));
            }
            return out.toString();
        }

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
            if (kind.equals("Expressie")) s = s.replace(" afgerond op een geheel getal", " afgerond op 0 decimalen");
            return s;
        }

        /** a reference as uchar spells its name; the text may carry an article or a plural */
        private String reference(Template.Mark t, boolean rate) {
            String shown = Template.plain(t), id = target(t);
            JsonNode to = nodes.get(id);
            if (to == null) { // a base concept of ALEF: a unit, a period or a day kind
                if (shown.equals("schrikkeldag")) leapDay = true;
                return shown;
            }
            String name = name(to);
            switch (Smi.concept(to)) {
                case "ObjectType", "UnivOnderwerp" -> {
                    String type = types.get(name.toLowerCase()), plural = to.path("meervoudsvorm").asText();
                    if (type == null) throw new SmiRefusal("an object that is no object type: '" + shown + "'");
                    if (shown.equalsIgnoreCase(name)) return type;
                    if (shown.equalsIgnoreCase(plural)) return Names.type(plural);
                    throw new SmiRefusal("the object type '" + name + "' written as '" + shown + "'");
                }
                case "Attribuut", "Kenmerk", "Parameter" -> {
                    if (rates.contains(id) && !rate) throw new SmiRefusal("a percentage per unit of time is translated as a percentage of a value only: '" + shown + "'");
                    int at = shown.indexOf(name);
                    if (at < 0) {
                        if (names.member(name).equals(name)) return shown;
                        throw new SmiRefusal("the name '" + name + "' written as '" + shown + "'");
                    }
                    return shown.substring(0, at) + names.member(name) + shown.substring(at + name.length());
                }
                default -> throw new SmiRefusal("a reference to a " + Smi.concept(to) + " is not translated: '" + shown + "'");
            }
        }
    }
}
