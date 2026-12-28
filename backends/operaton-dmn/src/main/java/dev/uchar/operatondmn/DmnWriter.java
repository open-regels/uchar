package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/** Writes decisions as DMN 1.3. The extension elements carry where a decision comes from: rule, source text, statute. */
final class DmnWriter {
    private DmnWriter() {}

    static String write(List<Lowering.Decision> decisions) {
        StringBuilder x = new StringBuilder("""
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/" xmlns:camunda="http://camunda.org/schema/1.0/dmn" xmlns:uchar="https://uchar.dev/trace" id="definitions" name="uchar" namespace="https://uchar.dev/dmn">
                """);
        for (Lowering.Decision d : decisions) {
            String id = d.id();
            x.append("<decision id=\"").append(id).append("\" name=\"").append(escape(d.name())).append("\" camunda:historyTimeToLive=\"1\">\n");
            if (!d.forms().isEmpty()) {
                x.append("  <extensionElements>\n");
                for (JsonNode f : d.forms()) form(x, f);
                x.append("  </extensionElements>\n");
            }
            x.append("  <variable id=\"v_").append(id).append("\" name=\"").append(id).append("\"/>\n");
            int i = 0;
            List<String> requires = new ArrayList<>(d.requires());
            if (!id.equals("given") && d.body().contains("given.")) requires.add("given");
            for (String r : requires)
                x.append("  <informationRequirement id=\"r_").append(id).append('_').append(i++).append("\"><requiredDecision href=\"#").append(r).append("\"/></informationRequirement>\n");
            x.append("  <literalExpression id=\"l_").append(id).append("\" expressionLanguage=\"feel\"><text>").append(escape(d.body())).append("</text></literalExpression>\n</decision>\n");
        }
        return x.append("</definitions>\n").toString();
    }

    private static void form(StringBuilder x, JsonNode form) {
        if (form.has("defaults")) for (JsonNode d : form.get("defaults")) nested(x, d, Model.name(form));
        else {
            JsonNode v = form.get("versions").get(0), source = v.has("source") ? v.get("source") : v.path("target").path("source");
            rule(x, Model.name(form), source, form.path("statuteAnnotations"));
        }
    }

    private static void nested(StringBuilder x, JsonNode d, String name) {
        rule(x, d.path("name").asText(name), d.path("source"), d.path("statuteAnnotations"));
        for (JsonNode m : d.path("exceptions").path("members")) for (JsonNode y : m.get("defaults")) nested(x, y, name);
    }

    private static void rule(StringBuilder x, String name, JsonNode source, JsonNode annotations) {
        x.append("    <uchar:rule name=\"").append(escape(name)).append('"');
        if (source.has("line")) x.append(" line=\"").append(source.get("line").asText()).append('"');
        x.append('>');
        if (source.hasNonNull("snippet")) x.append("<uchar:source>").append(escape(source.get("snippet").asText())).append("</uchar:source>");
        for (JsonNode a : annotations) x.append("<uchar:statute>").append(escape(a.asText())).append("</uchar:statute>");
        x.append("</uchar:rule>\n");
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
