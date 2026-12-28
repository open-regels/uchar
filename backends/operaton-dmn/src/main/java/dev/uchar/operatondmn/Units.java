package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

/** The unit algebra of RUNTIME-SEMANTICS ch. 2.6. It is static: only constant factors reach the DMN. */
final class Units {
    record Atom(String abbreviation, String unitClass, Fraction factor) {}

    private static final Comparator<Atom> ORDER = Comparator.comparing(Atom::abbreviation).thenComparing(Atom::unitClass)
            .thenComparing(a -> a.factor().toString());

    /** a unit and the constant its value takes */
    record Scaled(TreeMap<Atom, Integer> unit, Fraction factor) {}

    private Units() {}

    static TreeMap<Atom, Integer> none() { return new TreeMap<>(ORDER); }

    static TreeMap<Atom, Integer> of(JsonNode datatype) {
        TreeMap<Atom, Integer> out = none();
        for (JsonNode u : datatype.path("unit")) {
            out.put(atom(u), u.path("exponent").asInt(1));
        }
        return out;
    }

    static Atom atom(JsonNode u) {
        JsonNode f = u.path("factorToCanonical");
        Fraction factor = f.isMissingNode() ? Fraction.ONE : new Fraction(new BigInteger(f.get("num").asText()), new BigInteger(f.get("den").asText()));
        String abbreviation = u.get("abbreviation").asText();
        return new Atom(abbreviation, u.path("canonical").asText(abbreviation), factor);
    }

    /** rules 2 and 3: the product, or with sign -1 the quotient */
    static Scaled times(TreeMap<Atom, Integer> u, TreeMap<Atom, Integer> v, int sign) {
        TreeMap<Atom, Integer> out = none();
        out.putAll(u);
        Fraction c = Fraction.ONE;
        for (Map.Entry<Atom, Integer> e : v.entrySet()) {
            Atom b = e.getKey();
            int power = e.getValue() * sign;
            Atom a = out.containsKey(b) ? b
                    : out.keySet().stream().filter(x -> x.unitClass().equals(b.unitClass())).findFirst().orElse(b);
            if (!a.equals(b)) c = c.times(b.factor().over(a.factor()).pow(power));
            out.merge(a, power, Integer::sum);
        }
        out.values().removeIf(x -> x == 0);
        return new Scaled(out, c);
    }

    /** the constant that restates a value of unit u into unit v; a side without a unit adopts the other's */
    static Fraction convert(TreeMap<Atom, Integer> u, TreeMap<Atom, Integer> v) {
        if (u.isEmpty() || v.isEmpty()) return Fraction.ONE;
        if (!dimension(u).equals(dimension(v))) throw DmnCode.INCOMPATIBLE_UNITS.refuse(show(u) + " and " + show(v));
        return total(u).over(total(v));
    }

    static TreeMap<Atom, Integer> join(TreeMap<Atom, Integer> u, TreeMap<Atom, Integer> v) { return u.isEmpty() ? v : u; }

    private static Map<String, Integer> dimension(TreeMap<Atom, Integer> u) {
        Map<String, Integer> d = new TreeMap<>();
        u.forEach((a, e) -> d.merge(a.unitClass(), e, Integer::sum));
        d.values().removeIf(x -> x == 0);
        return d;
    }

    private static Fraction total(TreeMap<Atom, Integer> u) {
        Fraction f = Fraction.ONE;
        for (Map.Entry<Atom, Integer> e : u.entrySet()) f = f.times(e.getKey().factor().pow(e.getValue()));
        return f;
    }

    private static String show(TreeMap<Atom, Integer> u) {
        StringBuilder s = new StringBuilder();
        u.forEach((a, e) -> s.append(s.isEmpty() ? "" : "·").append(a.abbreviation()).append(e == 1 ? "" : "^" + e));
        return s.toString();
    }
}
