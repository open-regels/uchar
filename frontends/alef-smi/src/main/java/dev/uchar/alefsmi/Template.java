package dev.uchar.alefsmi;

import java.util.ArrayList;
import java.util.List;

/** The text of a rule version as a tree: "{{o3:… {{t2:vervaldatum}} …}}", where o is a form and t a reference. */
sealed interface Template {
    record Text(String text) implements Template {}

    /** key: "o3" or "t2"; the empty key is the whole text */
    record Mark(String key, List<Template> parts) implements Template {
        boolean form() { return key.startsWith("o"); }
    }

    static Mark parse(String s) {
        int[] at = {0};
        Mark m = new Mark("", parts(s, at, false));
        return m;
    }

    private static List<Template> parts(String s, int[] at, boolean inside) {
        List<Template> out = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (at[0] < s.length()) {
            if (s.startsWith("{{{", at[0])) text.append(s.charAt(at[0]++)); // the brace of a set, before a mark
            else if (s.startsWith("{{", at[0])) {
                flush(text, out);
                int colon = s.indexOf(':', at[0]);
                String key = colon < 0 ? "" : s.substring(at[0] + 2, colon);
                if (!key.matches("[ot]\\d+")) throw new SmiRefusal("a mark without a key in the text of a rule: " + s.substring(at[0], Math.min(s.length(), at[0] + 30)));
                at[0] = colon + 1;
                out.add(new Mark(key, parts(s, at, true)));
            } else if (inside && s.startsWith("}}", at[0])) {
                at[0] += 2;
                flush(text, out);
                return out;
            } else text.append(s.charAt(at[0]++));
        }
        if (inside) throw new SmiRefusal("a mark that is not closed in the text of a rule: " + s);
        flush(text, out);
        return out;
    }

    private static void flush(StringBuilder text, List<Template> out) {
        if (!text.isEmpty()) out.add(new Text(text.toString()));
        text.setLength(0);
    }

    static String plain(Template t) {
        if (t instanceof Text x) return x.text();
        StringBuilder b = new StringBuilder();
        for (Template p : ((Mark) t).parts()) b.append(plain(p));
        return b.toString();
    }
}
