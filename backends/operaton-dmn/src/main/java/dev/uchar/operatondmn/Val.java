package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.TreeMap;

/** A FEEL expression with the representation of its value, its unit, and the datatype of a list, a record or a constructor value. */
record Val(String code, Rep rep, TreeMap<Units.Atom, Integer> unit, JsonNode type) {
    /**
     * a FEEL number, a fraction {n, d}, an ISO date text, a date with its time as a text of fixed length, a text, a boolean;
     * NESTED: a list as a FEEL list, a record as a context of its fields, a constructor value as {c, p}, all names folded and
     * the values inside in the text that crosses decisions, one text per value, so that equal values are equal in FEEL
     */
    enum Rep { DEC, RAT, DATE, TIME, TEXT, BOOL, NESTED }

    Val(String code, Rep rep) { this(code, rep, Units.none()); }

    Val(String code, Rep rep, TreeMap<Units.Atom, Integer> unit) { this(code, rep, unit, null); }

    boolean number() { return rep == Rep.DEC || rep == Rep.RAT; }

    boolean literal() { return code.matches("-?[\\d.]+"); }

    Val with(TreeMap<Units.Atom, Integer> u) { return new Val(code, rep, u, type); }

    /** the same kind of value from other code */
    Val as(String other) { return new Val(other, rep, unit, type); }
}
